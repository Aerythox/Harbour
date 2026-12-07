package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import java.time.Clock
import java.time.Instant

/**
 * TEMPORARY: replace with Moe's Room implementation in AppContainer.
 *
 * Follows the [SessionRepository] contract so tests written against it also hold for the Room
 * version. Keeps an audit list so tests can assert what was logged.
 */
class InMemorySessionRepository(
    private val items: InMemoryItemRepository,
    private val clock: Clock = Clock.systemUTC(),
) : SessionRepository {

    enum class Status { Open, Confirmed, Expired, Cancelled }

    enum class AuditEvent {
        SESSION_OPENED,
        SESSION_CONFIRMED,
        SESSION_EXPIRED,
        SESSION_CANCELLED,
        EXPIRE_ITEM_SKIPPED,
        RETURNED_BY_OTHER,
    }

    /** What triggered an expiry. Recorded in the SESSION_EXPIRED audit row as "trigger". */
    enum class ExpiryTrigger { CLOSE, ORPHAN_ON_OPEN, ORPHAN_ON_START }

    data class StoredLine(val line: SessionLine, val scannedAt: Instant)

    data class StoredSession(
        val id: String,
        val opener: User,
        val status: Status,
        val openedAt: Instant,
        val expiresAt: Instant,
        val lines: List<StoredLine> = emptyList(),
        val closedAt: Instant? = null,
        val confirmedAt: Instant? = null,
    )

    data class AuditEntry(
        val sessionId: String?,
        val actorUserId: String?,
        val event: AuditEvent,
        val details: Map<String, String>,
        val at: Instant,
    )

    private val lock = Any()
    private val sessions = LinkedHashMap<String, StoredSession>()
    private val audit = mutableListOf<AuditEntry>()

    fun session(id: String): StoredSession? = synchronized(lock) { sessions[id] }

    fun auditLog(): List<AuditEntry> = synchronized(lock) { audit.toList() }

    override suspend fun open(sessionId: String, opener: User, openedAt: Instant, expiresAt: Instant) {
        synchronized(lock) {
            check(sessionId !in sessions) { "Session $sessionId already exists" }
            sessions.values.filter { it.status == Status.Open }.forEach {
                expireTx(it, openedAt, ExpiryTrigger.ORPHAN_ON_OPEN)
            }
            sessions[sessionId] = StoredSession(sessionId, opener, Status.Open, openedAt, expiresAt)
            log(sessionId, opener.id, AuditEvent.SESSION_OPENED, emptyMap(), openedAt)
        }
    }

    override suspend fun saveDraft(sessionId: String, lines: List<SessionLine>) {
        synchronized(lock) {
            val session = sessions[sessionId]?.takeIf { it.status == Status.Open }
                ?: throw SessionNotOpen(sessionId)
            val scannedAt = session.lines.associate { it.line.item.id to it.scannedAt }
            val now = clock.instant()
            sessions[sessionId] = session.copy(
                lines = lines.map { StoredLine(it, scannedAt[it.item.id] ?: now) },
            )
        }
    }

    override suspend fun close(sessionId: String, outcome: SessionOutcome, at: Instant) {
        synchronized(lock) {
            val session = sessions[sessionId] ?: throw SessionNotOpen(sessionId)
            if (session.status != Status.Open) {
                if (session.status == outcome.toStatus()) return // idempotent retry
                throw SessionNotOpen(sessionId)
            }
            when (outcome) {
                SessionOutcome.Confirmed -> confirmTx(session, at)
                SessionOutcome.Expired -> expireTx(session, at, ExpiryTrigger.CLOSE)
                SessionOutcome.Cancelled -> {
                    sessions[session.id] = session.copy(status = Status.Cancelled, closedAt = at)
                    log(session.id, session.opener.id, AuditEvent.SESSION_CANCELLED, emptyMap(), at)
                }
            }
        }
    }

    override suspend fun expireLeftovers(now: Instant): Int = synchronized(lock) {
        val open = sessions.values.filter { it.status == Status.Open }
        open.forEach { expireTx(it, now, ExpiryTrigger.ORPHAN_ON_START) }
        open.size
    }

    /** Must hold [lock]. Checks every line first, so a conflict changes nothing. */
    private fun confirmTx(session: StoredSession, at: Instant) {
        val conflicts = session.lines.map { it.line }.filter { changedSinceScan(it) }.map { it.item.id }
        if (conflicts.isNotEmpty()) throw SessionConflict(conflicts)

        session.lines.forEach { stored ->
            val line = stored.line
            val current = items.current(line.item.code) ?: return@forEach
            when (line.action) {
                LineAction.Take -> items.put(current.copy(status = ItemStatus.Held, holder = session.opener))
                LineAction.Return -> {
                    items.put(current.copy(status = ItemStatus.Available, holder = null))
                    val prev = line.prevHolder
                    if (prev != null && prev.id != session.opener.id) {
                        log(
                            session.id, session.opener.id, AuditEvent.RETURNED_BY_OTHER,
                            mapOf("itemId" to line.item.id, "prevHolderId" to prev.id), at,
                        )
                    }
                }
            }
        }
        sessions[session.id] = session.copy(status = Status.Confirmed, closedAt = at, confirmedAt = at)
        log(session.id, session.opener.id, AuditEvent.SESSION_CONFIRMED, emptyMap(), at)
    }

    /** Must hold [lock]. Takes: status at scan; returns: status and holder at scan. */
    private fun changedSinceScan(line: SessionLine): Boolean {
        val current = items.current(line.item.code) ?: return true
        return when (line.action) {
            LineAction.Take -> current.status != line.item.status
            LineAction.Return ->
                current.status != line.item.status || current.holder?.id != line.prevHolder?.id
        }
    }

    /** Must hold [lock]. The one expiry path for close(Expired), open() and expireLeftovers(). */
    private fun expireTx(session: StoredSession, at: Instant, trigger: ExpiryTrigger) {
        session.lines.map { it.line }.filter { it.action == LineAction.Take }.forEach { line ->
            val current = items.current(line.item.code)
            if (current?.status == ItemStatus.Available) {
                items.put(current.copy(status = ItemStatus.Unverified, holder = session.opener))
            } else {
                log(
                    session.id, null, AuditEvent.EXPIRE_ITEM_SKIPPED,
                    mapOf("itemId" to line.item.id, "status" to (current?.status?.name ?: "UNKNOWN")), at,
                )
            }
        }
        sessions[session.id] = session.copy(status = Status.Expired, closedAt = at)
        log(session.id, null, AuditEvent.SESSION_EXPIRED, mapOf("trigger" to trigger.name), at)
    }

    private fun log(sessionId: String?, actorId: String?, event: AuditEvent, details: Map<String, String>, at: Instant) {
        audit += AuditEntry(sessionId, actorId, event, details, at)
    }

    private fun SessionOutcome.toStatus() = when (this) {
        SessionOutcome.Confirmed -> Status.Confirmed
        SessionOutcome.Expired -> Status.Expired
        SessionOutcome.Cancelled -> Status.Cancelled
    }
}
