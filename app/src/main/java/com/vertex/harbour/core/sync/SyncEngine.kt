package com.vertex.harbour.core.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Offline-first sync (SERVER.md "Offline-first", skill harbour-offline-sync).
// Plain Kotlin behind interfaces: the Room outbox, the HTTP client and the WorkManager worker plug
// in from outside, so every rule here is unit-tested without Android.

/** One queued change. [payload] is already-encoded JSON; op_id and seq are fixed when it is written. */
data class SyncOp(
    val opId: String,
    val seq: Long,
    val type: String,
    val payload: String,
    val actorCardholderId: String?,
    val occurredAt: Long,
)

/** Every result is final: the op is never sent again unless the server asks to resend from its seq. */
enum class OpResult { APPLIED, CONFLICT, REJECTED }

/** One server-leased block of INV numbers. */
data class LabelBlock(val prefix: String, val firstValue: Long, val lastValue: Long)

/** A valid card as the server sends it: hashed number, short names only, never a full name. */
data class CachedCard(
    val cardHash: String,
    val cardholderId: String,
    val displayName: String,
    val greetingName: String,
    val role: String,
    val status: String,
    /** Card end date (always set by the access system); expired cards stop working offline. */
    val validUntil: Long,
)

sealed interface PushReply {
    /** Per-op results inside a 200. [conflicts] is the server's open-conflict count, for admins. */
    data class Results(val results: Map<String, OpResult>, val conflicts: Int) : PushReply

    /** The server is missing earlier ops and wants everything from [expectedSeq] again. */
    data class ResendFrom(val expectedSeq: Long) : PushReply

    /**
     * The phone's numbering restarted (reinstall or cleared data): its unsent ops use seqs the
     * server already has for other ops. Renumber them to follow [afterSeq] and send again.
     */
    data class Rebase(val afterSeq: Long) : PushReply
}

/** How a call to the Harbour server can fail; decides retry vs. stop. */
sealed class SyncFailure(message: String) : Exception(message) {
    /** No connection or timeout: retry with backoff. */
    class Network(cause: Throwable? = null) : SyncFailure("network") {
        init { cause?.let(::initCause) }

        /** Why, for people: null when it's just no network (the footer already says Offline). */
        val problem: String? get() = when (cause) {
            is java.net.UnknownHostException -> CANT_FIND
            is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException -> CANT_REACH
            else -> null
        }

        companion object {
            const val CANT_FIND = "Can't find the server address"
            const val CANT_REACH = "Can't reach the server"
        }
    }

    /** 5xx: retry with backoff. */
    class Server(val code: Int) : SyncFailure("server $code")

    /** 401 / 403: the device token is bad. Don't retry; an admin has to look. */
    class Unauthorized(val code: Int) : SyncFailure("unauthorized $code")

    /** Any other 4xx: the request itself is wrong. Stop and keep the outbox. */
    class BadRequest(val code: Int) : SyncFailure("bad request $code")
}

interface SyncApi {
    suspend fun pushOps(ops: List<SyncOp>): PushReply
    suspend fun cardCache(): List<CachedCard>
    suspend fun leaseLabels(): LabelBlock
    /** Every item as the server has it, for the pull after a push. */
    suspend fun items(): List<RemoteItem> = emptyList()
}

/** An item as the server has it. Times are epoch millis; ids are cardholder ids. */
data class RemoteItem(
    val id: String,
    val code: String,
    val productBarcode: String?,
    val name: String,
    val status: String,
    val holderId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val statusChangedAt: Long,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val deletedById: String? = null,
    val deletedReason: String? = null,
    val deletedNote: String? = null,
)

/** Where pulled items go. Never overwrites while the phone has unsent changes. */
fun interface ItemStore {
    /** Returns how many items were added or changed. */
    suspend fun merge(items: List<RemoteItem>, at: Long): Int

    companion object {
        val None = ItemStore { _, _ -> 0 }
    }
}

/** The phone's queue. Rows stay after they get a result, so a resend request can still be met. */
interface Outbox {
    /** Ops without a result, lowest seq first. */
    suspend fun unsent(limit: Int): List<SyncOp>

    /** All ops from [seq] on, results or not, lowest first. */
    suspend fun from(seq: Long, limit: Int): List<SyncOp>
    suspend fun recordResults(results: Map<String, OpResult>, at: Long)
    /** Renumbers unsent ops, in order, to start at [afterSeq] + 1; later ops follow them. */
    suspend fun rebase(afterSeq: Long)
}

/** Replaces the whole card list (people are upserted, never removed). */
interface CardCacheStore {
    suspend fun replaceAll(cards: List<CachedCard>, at: Long)
}

interface LabelStore {
    /** Unused numbers left across all leased blocks. */
    suspend fun remaining(): Long
    suspend fun add(block: LabelBlock)
}

sealed interface SyncOutcome {
    data class Synced(val at: Long, val sent: Int, val conflicts: Int) : SyncOutcome

    /** Temporary: WorkManager should back off and run again. */
    data class RetryLater(val reason: String) : SyncOutcome

    /** Won't fix itself: sync stops until an admin acts. The outbox is kept. */
    /** [revoked]: the phone's login was refused, i.e. someone switched this phone off. */
    data class NeedsAdmin(val reason: String, val revoked: Boolean = false) : SyncOutcome
}

/** What the screens show: Synced / Offline · N waiting, and the admin's problem if any. */
data class SyncStatus(
    val lastSyncAt: Long? = null,
    val offline: Boolean = false,
    val conflicts: Int = 0,
    val needsAdmin: String? = null,
    /** The phone's login was refused (401/403): it was switched off and must be connected again. */
    val revoked: Boolean = false,
    /** The last try failed on the address itself ("Can't find the server address"). Retried; cleared on success. */
    val unreachable: String? = null,
)

class SyncEngine(
    private val api: SyncApi,
    private val outbox: Outbox,
    private val cards: CardCacheStore,
    private val labels: LabelStore,
    private val clock: () -> Long,
    initial: SyncStatus = SyncStatus(),
    private val items: ItemStore = ItemStore.None,
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(initial)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** One full run: push the outbox, then pull cards, then top up labels. Never two at once. */
    suspend fun runOnce(): SyncOutcome = mutex.withLock {
        val outcome = try {
            val (sent, conflicts) = push()
            cards.replaceAll(api.cardCache(), clock())
            // After cards, so holders are known. Skipped by the store while changes are unsent.
            items.merge(api.items(), clock())
            if (labels.remaining() < LABEL_REFILL_BELOW) labels.add(api.leaseLabels())
            SyncOutcome.Synced(clock(), sent, conflicts)
        } catch (e: SyncFailure) {
            when (e) {
                is SyncFailure.Network -> SyncOutcome.RetryLater(e.problem ?: "offline")
                is SyncFailure.Server -> SyncOutcome.RetryLater("server ${e.code}")
                is SyncFailure.Unauthorized -> SyncOutcome.NeedsAdmin("This phone isn't accepted by the database (${e.code}). An admin needs to connect it again.", revoked = true)
                is SyncFailure.BadRequest -> SyncOutcome.NeedsAdmin("The database refused a change (${e.code}).")
            }
        } catch (e: ProtocolError) {
            SyncOutcome.NeedsAdmin(e.message ?: "Sync stopped.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A bug, not the network: show it instead of leaving "N changes waiting" with no reason.
            SyncOutcome.NeedsAdmin("Sync stopped by an error in the app (${e.javaClass.simpleName}). Tell whoever manages Harbour.")
        }
        _status.value = when (outcome) {
            is SyncOutcome.Synced -> _status.value.copy(
                lastSyncAt = outcome.at, offline = false, needsAdmin = null, revoked = false, unreachable = null,
                conflicts = if (outcome.sent > 0) outcome.conflicts else _status.value.conflicts,
            )
            is SyncOutcome.RetryLater -> _status.value.copy(
                offline = true,
                unreachable = outcome.reason.takeIf { it == SyncFailure.Network.CANT_FIND || it == SyncFailure.Network.CANT_REACH },
            )
            is SyncOutcome.NeedsAdmin -> _status.value.copy(offline = false, needsAdmin = outcome.reason, revoked = outcome.revoked)
        }
        outcome
    }

    /** Pulls the card list only (a tapped card wasn't on it). True when the list was replaced. */
    suspend fun refreshCards(): Boolean = mutex.withLock {
        try {
            cards.replaceAll(api.cardCache(), clock())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Sends unsent ops in seq order, batch by batch. Returns (ops sent, last conflict count). */
    private suspend fun push(): Pair<Int, Int> {
        var sent = 0
        var conflicts = _status.value.conflicts
        var resendFrom: Long? = null
        var rebasedAfter: Long? = null
        while (true) {
            val batch = resendFrom?.let { outbox.from(it, BATCH) } ?: outbox.unsent(BATCH)
            if (batch.isEmpty()) return sent to conflicts
            when (val reply = api.pushOps(batch)) {
                is PushReply.ResendFrom -> {
                    // Asking again for the same place means the server can't use what we have.
                    if (resendFrom == reply.expectedSeq) throw ProtocolError("The server keeps asking for change ${reply.expectedSeq}.")
                    val first = outbox.from(reply.expectedSeq, 1).firstOrNull()
                    if (first?.seq != reply.expectedSeq) throw ProtocolError("The server wants change ${reply.expectedSeq}, which this phone no longer has.")
                    resendFrom = reply.expectedSeq
                }
                is PushReply.Rebase -> {
                    // Twice for the same place means renumbering didn't help: stop for an admin.
                    if (rebasedAfter == reply.afterSeq) throw ProtocolError("The server keeps refusing this phone's change numbers.")
                    outbox.rebase(reply.afterSeq)
                    rebasedAfter = reply.afterSeq
                    resendFrom = null
                }
                is PushReply.Results -> {
                    // A reply that skips ops would loop forever; record nothing and stop.
                    val missing = batch.filter { it.opId !in reply.results }
                    if (missing.isNotEmpty()) throw ProtocolError("The server didn't answer for ${missing.size} change(s).")
                    outbox.recordResults(reply.results, clock())
                    sent += batch.size
                    conflicts = reply.conflicts
                    resendFrom = null
                }
            }
        }
    }

    private class ProtocolError(message: String) : Exception(message)

    companion object {
        const val BATCH = 50
        const val LABEL_REFILL_BELOW = 20L
    }
}
