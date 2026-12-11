package com.vertex.harbour.domain

import com.vertex.harbour.directus.DirectusApi
import com.vertex.harbour.directus.JsonRow
import com.vertex.harbour.directus.eq
import com.vertex.harbour.directus.gte
import com.vertex.harbour.directus.isIn
import com.vertex.harbour.directus.long
import com.vertex.harbour.directus.lt
import com.vertex.harbour.directus.obj
import com.vertex.harbour.directus.str
import com.vertex.harbour.directus.where
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class ItemStatus { AVAILABLE, HELD, UNVERIFIED, MISSING }
enum class SessionStatus { OPEN, CONFIRMED, EXPIRED, CANCELLED }
enum class LineAction { TAKE, RETURN }

data class Item(
    val id: String, val code: String, val name: String, val status: ItemStatus,
    val holderId: String?, val productBarcode: String?,
)

data class Session(
    val id: String, val openerId: String, val deviceId: String, val status: SessionStatus,
    val openedAt: Instant, val expiresAt: Instant,
)

data class Line(
    val id: String, val sessionId: String, val itemId: String, val action: LineAction,
    val statusAtScan: ItemStatus, val prevHolderId: String?, val scannedAt: Instant,
)

/** Results the phone API turns into JSON. */
sealed interface ScanResult {
    data class Added(val line: Line, val item: Item) : ScanResult
    data class Already(val line: Line, val item: Item) : ScanResult
    /** Several units of the scanned store barcode are not on the list yet: the phone shows the picker. */
    data class Pick(val units: List<Item>) : ScanResult
    data class AllListed(val count: Int) : ScanResult
    data object Unknown : ScanResult
}

sealed interface ConfirmResult {
    data class Confirmed(val session: Session) : ConfirmResult
    data class Conflict(val itemIds: List<String>) : ConfirmResult
    data object WrongCard : ConfirmResult
}

sealed interface RegisterResult {
    data class Registered(val item: Item) : RegisterResult
    data object InvalidName : RegisterResult
    data class InvalidBarcode(val reason: String) : RegisterResult
}

/** The session isn't OPEN (any more) or isn't this device's: the phone shows the outcome. */
class SessionNotOpen(val status: SessionStatus?) : RuntimeException("Session not open: $status")

/**
 * The single writer for Harbour's own collections (SERVER.md). Directus has no multi-table transactions, so:
 * every custody write runs under [lock], the audit row is written LAST as the commit marker, and
 * [repair] finishes closes that crashed before their audit row.
 */
class Harbour(
    private val db: DirectusApi,
    private val clock: Clock,
    tables: Company.Tables,
    private val sessionLength: Duration = Duration.ofSeconds(180),
) {
    // Named by the company's table prefix (harbour-company.json).
    private val ITEMS = tables.items
    private val SESSIONS = tables.sessions
    private val LINES = tables.sessionItems
    private val AUDIT = tables.audit
    private val COUNTER = tables.labelCounter

    private val lock = Mutex()
    private val confirmGrace = Duration.ofSeconds(10)

    private fun now(): Instant = clock.instant()

    // ---------- Items ----------

    sealed interface Lookup {
        data class Found(val item: Item) : Lookup
        data class StoreBarcode(val units: List<Item>) : Lookup
        data object Unknown : Lookup
    }

    suspend fun lookup(code: String): Lookup {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return Lookup.Unknown
        db.list(ITEMS, where("code" to eq(trimmed)), limit = 1).firstOrNull()?.let { return Lookup.Found(it.toItem()) }
        val units = productUnits(trimmed)
        return if (units.isEmpty()) Lookup.Unknown else Lookup.StoreBarcode(units)
    }

    /** Items registered under a store barcode, oldest first. */
    suspend fun productUnits(barcode: String): List<Item> =
        db.list(ITEMS, where("product_barcode" to eq(barcode)), sort = "created_at").map { it.toItem() }

    suspend fun register(name: String, productBarcode: String?, admin: Person): RegisterResult {
        require(admin.role == Role.ADMIN) { "Only an admin can register items" }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return RegisterResult.InvalidName
        if (productBarcode != null) barcodeProblem(productBarcode)?.let { return RegisterResult.InvalidBarcode(it) }
        return lock.withLock {
            // Raise the counter first: a crash can skip a number but never reuse one (rule 8).
            val counter = db.list(COUNTER, where("prefix" to eq(LABEL_PREFIX)), limit = 1).firstOrNull()
                ?: error("Label counter row missing")
            val next = (counter.long("last_value") ?: 0) + 1
            db.update(COUNTER, LABEL_PREFIX, obj("last_value" to next))
            val code = "%s-%06d".format(LABEL_PREFIX, next)
            check(CODE_PATTERN.matches(code)) { "Label range exhausted" }
            val at = now().toString()
            val item = Item(UUID.randomUUID().toString(), code, cleanName, ItemStatus.AVAILABLE, null, productBarcode)
            db.create(ITEMS, obj(
                "id" to item.id, "code" to code, "product_barcode" to productBarcode, "name" to cleanName,
                "status" to ItemStatus.AVAILABLE.name, "holder_cardholder_id" to null,
                "created_at" to at, "updated_at" to at, "status_changed_at" to at,
            ))
            audit(null, admin.id, "ITEM_REGISTERED", obj("itemId" to item.id, "code" to code, "productBarcode" to productBarcode))
            RegisterResult.Registered(item)
        }
    }

    private fun barcodeProblem(barcode: String): String? = when {
        barcode.isBlank() -> "That barcode is empty"
        barcode != barcode.trim() -> "That barcode has spaces around it"
        barcode.startsWith("$LABEL_PREFIX-") -> "That's a Harbour label, not a store barcode"
        else -> null
    }

    // ---------- Sessions ----------

    /** Opens a session for [opener] on [deviceId], expiring a leftover OPEN one there first. */
    suspend fun open(opener: Person, deviceId: String): Session = lock.withLock {
        expireOverdueLocked()
        db.list(SESSIONS, where("device_id" to eq(deviceId), "status" to eq(SessionStatus.OPEN.name))).forEach {
            expireLocked(it.toSession(), "ORPHAN_ON_OPEN")
        }
        val at = now()
        val session = Session(UUID.randomUUID().toString(), opener.id, deviceId, SessionStatus.OPEN, at, at.plus(sessionLength))
        db.create(SESSIONS, obj(
            "id" to session.id, "opener_cardholder_id" to opener.id, "device_id" to deviceId,
            "status" to SessionStatus.OPEN.name, "opened_at" to at.toString(), "expires_at" to session.expiresAt.toString(),
        ))
        audit(session.id, opener.id, "SESSION_OPENED", obj("deviceId" to deviceId))
        session
    }

    suspend fun session(sessionId: String, deviceId: String): Pair<Session, List<Line>> = lock.withLock {
        val session = sessionLocked(sessionId, deviceId, requireOpen = false)
        session to lines(session.id)
    }

    suspend fun scan(sessionId: String, deviceId: String, code: String): ScanResult = lock.withLock {
        val session = sessionLocked(sessionId, deviceId)
        val current = lines(session.id)
        when (val found = lookup(code)) {
            Lookup.Unknown -> ScanResult.Unknown
            is Lookup.Found -> addLocked(session, current, found.item)
            is Lookup.StoreBarcode -> {
                val listed = current.map { it.itemId }.toSet()
                val open = found.units.filter { it.id !in listed }
                    .sortedBy { if (it.holderId == session.openerId) 0 else if (it.status == ItemStatus.AVAILABLE) 1 else 2 }
                when (open.size) {
                    0 -> ScanResult.AllListed(found.units.size)
                    1 -> addLocked(session, current, open.single())
                    else -> ScanResult.Pick(open)
                }
            }
        }
    }

    private suspend fun addLocked(session: Session, current: List<Line>, item: Item): ScanResult {
        current.firstOrNull { it.itemId == item.id }?.let { return ScanResult.Already(it, item) }
        val take = item.status == ItemStatus.AVAILABLE
        val line = Line(
            UUID.randomUUID().toString(), session.id, item.id,
            if (take) LineAction.TAKE else LineAction.RETURN,
            item.status, if (take) null else item.holderId, now(),
        )
        db.create(LINES, obj(
            "id" to line.id, "session_id" to line.sessionId, "item_id" to line.itemId, "action" to line.action.name,
            "status_at_scan" to line.statusAtScan.name, "prev_holder_cardholder_id" to line.prevHolderId,
            "scanned_at" to line.scannedAt.toString(),
        ))
        return ScanResult.Added(line, item)
    }

    /** Removes a draft line. Needs DELETE on the session_items collection (pending the user's OK). */
    suspend fun removeLine(sessionId: String, deviceId: String, itemId: String) = lock.withLock {
        val session = sessionLocked(sessionId, deviceId)
        lines(session.id).filter { it.itemId == itemId }.forEach { db.delete(LINES, it.id) }
    }

    suspend fun confirm(sessionId: String, deviceId: String, tapped: Person): ConfirmResult = lock.withLock {
        val session = sessionLocked(sessionId, deviceId)
        if (tapped.id != session.openerId) return@withLock ConfirmResult.WrongCard
        val current = lines(session.id)
        val items = itemsById(current.map { it.itemId })
        val conflicts = current.filter { line ->
            val item = items[line.itemId] ?: return@filter true
            when (line.action) {
                LineAction.TAKE -> item.status != ItemStatus.AVAILABLE
                LineAction.RETURN -> item.status != line.statusAtScan || item.holderId != line.prevHolderId
            }
        }
        if (conflicts.isNotEmpty()) return@withLock ConfirmResult.Conflict(conflicts.map { it.itemId })
        val at = now()
        db.update(SESSIONS, session.id, obj(
            "status" to SessionStatus.CONFIRMED.name, "closed_at" to at.toString(), "confirmed_at" to at.toString(),
        ))
        applyConfirmedLocked(session, current, at)
        audit(session.id, session.openerId, "SESSION_CONFIRMED", lineSummary(current))
        ConfirmResult.Confirmed(session.copy(status = SessionStatus.CONFIRMED))
    }

    suspend fun cancel(sessionId: String, deviceId: String) = lock.withLock {
        val session = sessionLocked(sessionId, deviceId)
        db.update(SESSIONS, session.id, obj("status" to SessionStatus.CANCELLED.name, "closed_at" to now().toString()))
        audit(session.id, session.openerId, "SESSION_CANCELLED", obj())
    }

    /** Explicit expiry from the phone (takeover). The timer side is [expireOverdue]. */
    suspend fun expire(sessionId: String, deviceId: String) = lock.withLock {
        expireLocked(sessionLocked(sessionId, deviceId), "CLOSE")
    }

    /** Server-owned time (rule 10): called by every session call and by a periodic job. */
    suspend fun expireOverdue() = lock.withLock { expireOverdueLocked() }

    private suspend fun expireOverdueLocked() {
        val cutoff = now().minus(confirmGrace)
        db.list(SESSIONS, where("status" to eq(SessionStatus.OPEN.name), "expires_at" to lt(cutoff.toString())))
            .forEach { expireLocked(it.toSession(), "CLOSE") }
    }

    private suspend fun expireLocked(session: Session, trigger: String) {
        db.update(SESSIONS, session.id, obj("status" to SessionStatus.EXPIRED.name, "closed_at" to now().toString()))
        applyExpiredLocked(session, lines(session.id))
        audit(session.id, session.openerId, "SESSION_EXPIRED", obj("trigger" to trigger))
    }

    /**
     * Fetches the session for a call: it must belong to [deviceId], and (unless [requireOpen] is
     * false) be OPEN and not overdue. An overdue session is expired first.
     */
    private suspend fun sessionLocked(sessionId: String, deviceId: String, requireOpen: Boolean = true): Session {
        val row = db.list(SESSIONS, where("id" to eq(sessionId)), limit = 1).firstOrNull() ?: throw SessionNotOpen(null)
        var session = row.toSession()
        if (session.deviceId != deviceId) throw SessionNotOpen(null)
        // Calls (confirm included) are accepted up to 10 s past expires_at, for network delay.
        if (session.status == SessionStatus.OPEN && now().isAfter(session.expiresAt.plus(confirmGrace))) {
            expireLocked(session, "CLOSE")
            session = session.copy(status = SessionStatus.EXPIRED)
        }
        if (requireOpen && session.status != SessionStatus.OPEN) throw SessionNotOpen(session.status)
        return session
    }

    // ---------- Item effects (idempotent, so repair can re-apply them) ----------

    private suspend fun applyConfirmedLocked(session: Session, current: List<Line>, at: Instant) {
        val items = itemsById(current.map { it.itemId })
        for (line in current) {
            val item = items[line.itemId] ?: continue
            when (line.action) {
                LineAction.TAKE -> when {
                    item.status == ItemStatus.HELD && item.holderId == session.openerId -> Unit // already applied
                    item.status == ItemStatus.AVAILABLE -> setItem(item, ItemStatus.HELD, session.openerId, at)
                }
                LineAction.RETURN -> when {
                    item.status == ItemStatus.AVAILABLE -> Unit // already applied
                    item.status == line.statusAtScan && item.holderId == line.prevHolderId -> {
                        setItem(item, ItemStatus.AVAILABLE, null, at)
                        if (line.prevHolderId != null && line.prevHolderId != session.openerId) {
                            audit(session.id, session.openerId, "RETURNED_BY_OTHER", obj("itemId" to item.id, "prevHolderId" to line.prevHolderId))
                        }
                    }
                }
            }
        }
    }

    /** Expired: TAKE items become UNVERIFIED with the opener as provisional holder; RETURNs unchanged. */
    private suspend fun applyExpiredLocked(session: Session, current: List<Line>) {
        val items = itemsById(current.filter { it.action == LineAction.TAKE }.map { it.itemId })
        val at = now()
        for (line in current.filter { it.action == LineAction.TAKE }) {
            val item = items[line.itemId] ?: continue
            when {
                item.status == ItemStatus.UNVERIFIED && item.holderId == session.openerId -> Unit // already applied
                item.status == ItemStatus.AVAILABLE -> setItem(item, ItemStatus.UNVERIFIED, session.openerId, at)
                else -> audit(session.id, session.openerId, "EXPIRE_ITEM_SKIPPED", obj("itemId" to item.id, "status" to item.status.name))
            }
        }
    }

    private suspend fun setItem(item: Item, status: ItemStatus, holderId: String?, at: Instant) {
        // Rule 3: holder set iff HELD or UNVERIFIED.
        check((holderId != null) == (status == ItemStatus.HELD || status == ItemStatus.UNVERIFIED))
        db.update(ITEMS, item.id, obj(
            "status" to status.name, "holder_cardholder_id" to holderId,
            "updated_at" to at.toString(), "status_changed_at" to at.toString(),
        ))
    }

    // ---------- Repair on start ----------

    /** Finishes sessions that were closed but crashed before their audit row (the commit marker). */
    suspend fun repair(lookBack: Duration = Duration.ofDays(3)): Int = lock.withLock {
        val closed = db.list(SESSIONS, where(
            "status" to isIn(listOf(SessionStatus.CONFIRMED.name, SessionStatus.EXPIRED.name, SessionStatus.CANCELLED.name)),
            "closed_at" to gte(now().minus(lookBack).toString()),
        )).map { it.toSession() }
        if (closed.isEmpty()) return@withLock 0
        val done = db.list(AUDIT, where(
            "session_id" to isIn(closed.map { it.id }),
            "event_type" to isIn(CLOSING_EVENTS.values.toList()),
        ), fields = listOf("session_id")).mapNotNull { it.str("session_id") }.toSet()
        val unfinished = closed.filter { it.id !in done }
        for (session in unfinished) {
            val current = lines(session.id)
            when (session.status) {
                SessionStatus.CONFIRMED -> applyConfirmedLocked(session, current, now())
                SessionStatus.EXPIRED -> applyExpiredLocked(session, current)
                else -> Unit
            }
            val details = if (session.status == SessionStatus.CONFIRMED) lineSummary(current) else obj()
            audit(session.id, session.openerId, CLOSING_EVENTS.getValue(session.status), JsonRowBuilder.with(details, "repaired" to true))
        }
        unfinished.size
    }

    // ---------- Reads ----------

    private suspend fun lines(sessionId: String): List<Line> =
        db.list(LINES, where("session_id" to eq(sessionId)), sort = "scanned_at").map { it.toLine() }

    suspend fun itemsById(ids: Collection<String>): Map<String, Item> =
        if (ids.isEmpty()) emptyMap()
        else db.list(ITEMS, where("id" to isIn(ids.distinct()))).map { it.toItem() }.associateBy { it.id }

    private suspend fun audit(sessionId: String?, actorId: String?, event: String, details: JsonRow) {
        db.create(AUDIT, obj(
            "session_id" to sessionId, "actor_cardholder_id" to actorId, "event_type" to event,
            "details" to details, "created_at" to now().toString(),
        ))
    }

    private fun lineSummary(current: List<Line>) = obj(
        "taken" to current.filter { it.action == LineAction.TAKE }.map { it.itemId },
        "returned" to current.filter { it.action == LineAction.RETURN }.map { it.itemId },
    )

    companion object {
        const val LABEL_PREFIX = "INV"
        val CODE_PATTERN = Regex("INV-[0-9]{6}")
        val CLOSING_EVENTS = mapOf(
            SessionStatus.CONFIRMED to "SESSION_CONFIRMED",
            SessionStatus.EXPIRED to "SESSION_EXPIRED",
            SessionStatus.CANCELLED to "SESSION_CANCELLED",
        )
    }
}

private object JsonRowBuilder {
    fun with(base: JsonRow, vararg extra: Pair<String, Any?>): JsonRow =
        JsonRow(base + obj(*extra))
}

private fun instant(text: String?): Instant? = text?.let { if (it.endsWith("Z") || it.contains('+')) Instant.parse(it) else Instant.parse(it + "Z") }

internal fun JsonRow.toItem() = Item(
    id = str("id")!!, code = str("code")!!, name = str("name")!!, status = ItemStatus.valueOf(str("status")!!),
    holderId = str("holder_cardholder_id"), productBarcode = str("product_barcode"),
)

internal fun JsonRow.toSession() = Session(
    id = str("id")!!, openerId = str("opener_cardholder_id")!!, deviceId = str("device_id")!!,
    status = SessionStatus.valueOf(str("status")!!), openedAt = instant(str("opened_at"))!!, expiresAt = instant(str("expires_at"))!!,
)

internal fun JsonRow.toLine() = Line(
    id = str("id")!!, sessionId = str("session_id")!!, itemId = str("item_id")!!,
    action = LineAction.valueOf(str("action")!!), statusAtScan = ItemStatus.valueOf(str("status_at_scan")!!),
    prevHolderId = str("prev_holder_cardholder_id"), scannedAt = instant(str("scanned_at"))!!,
)
