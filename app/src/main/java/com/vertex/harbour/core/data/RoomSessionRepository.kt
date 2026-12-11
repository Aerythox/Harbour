package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.DeviceEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.SessionEntity
import com.vertex.harbour.core.db.SessionItemEntity
import com.vertex.harbour.core.db.dbValue
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.sync.OpPayloads
import com.vertex.harbour.core.sync.appendOp
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * [SessionRepository] on the on-device database (owner: Moe). Every method is one transaction.
 *
 * Items are always addressed by id, never by code: a relabel changes an item's code, and a draft
 * line must keep pointing at the same physical unit.
 */
class RoomSessionRepository(
    private val db: HarbourDatabase,
    private val clock: Clock,
) : SessionRepository {

    private val sessions = db.sessionDao()
    private val items = db.itemDao()
    private val audit = db.auditDao()

    @Volatile
    private var deviceId: String? = null

    override suspend fun open(sessionId: String, opener: User, openedAt: Instant, expiresAt: Instant) {
        db.withTransaction {
            val device = thisDeviceId()
            sessions.openOnDevice(device).forEach { expireTx(it, openedAt, ExpiryTrigger.ORPHAN_ON_OPEN) }
            sessions.insert(
                SessionEntity(
                    id = sessionId,
                    openerUserId = opener.id,
                    deviceId = device,
                    status = OPEN,
                    openedAt = openedAt.toEpochMilli(),
                    expiresAt = expiresAt.toEpochMilli(),
                    closedAt = null,
                    confirmedAt = null,
                    resolvedByUserId = null,
                    resolution = null,
                ),
            )
            log(sessionId, opener.id, "SESSION_OPENED", emptyMap(), openedAt)
        }
    }

    override suspend fun saveDraft(sessionId: String, lines: List<SessionLine>) {
        db.withTransaction {
            sessions.session(sessionId)?.takeIf { it.status == OPEN } ?: throw SessionNotOpen(sessionId)
            val stored = sessions.lines(sessionId).associateBy { it.itemId }
            val wanted = lines.associateBy { it.item.id }

            val removed = stored.keys - wanted.keys
            if (removed.isNotEmpty()) sessions.deleteLines(sessionId, removed.toList())

            val now = clock.millis()
            lines.forEach { line ->
                val old = stored[line.item.id]
                val row = SessionItemEntity(
                    id = old?.id ?: UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    itemId = line.item.id,
                    action = line.action.dbValue,
                    statusAtScan = line.item.status.dbValue,
                    prevHolderUserId = line.prevHolder?.id,
                    scannedAt = old?.scannedAt ?: now,
                )
                when {
                    old == null -> sessions.insertLine(row)
                    old != row -> sessions.updateLine(row)
                }
            }
        }
    }

    override suspend fun close(sessionId: String, outcome: SessionOutcome, at: Instant) {
        db.withTransaction {
            val session = sessions.session(sessionId) ?: throw SessionNotOpen(sessionId)
            if (session.status != OPEN) {
                if (session.status == outcome.dbValue) return@withTransaction // idempotent retry
                throw SessionNotOpen(sessionId)
            }
            when (outcome) {
                SessionOutcome.Confirmed -> confirmTx(session, at)
                SessionOutcome.Expired -> expireTx(session, at, ExpiryTrigger.CLOSE)
                SessionOutcome.Cancelled -> {
                    val closed = session.copy(status = CANCELLED, closedAt = at.toEpochMilli())
                    sessions.update(closed)
                    log(session.id, session.openerUserId, "SESSION_CANCELLED", emptyMap(), at)
                    queueSession(closed, sessions.lines(session.id), at)
                }
            }
        }
    }

    override suspend fun expireLeftovers(now: Instant): Int = db.withTransaction {
        val open = sessions.allOpen()
        open.forEach { expireTx(it, now, ExpiryTrigger.ORPHAN_ON_START) }
        open.size
    }

    /** Inside a transaction. Checks every line before writing anything, so a conflict changes nothing. */
    private suspend fun confirmTx(session: SessionEntity, at: Instant) {
        val lines = sessions.lines(session.id)
        val current = lines.associate { it.itemId to items.entity(it.itemId) }

        val conflicts = lines.filter { line ->
            val item = current[line.itemId]
            when {
                item == null -> true
                line.action == TAKE -> item.status != line.statusAtScan
                else -> item.status != line.statusAtScan || item.holderUserId != line.prevHolderUserId
            }
        }.map { it.itemId }
        if (conflicts.isNotEmpty()) throw SessionConflict(conflicts)

        val ms = at.toEpochMilli()
        val closed = session.copy(status = CONFIRMED, closedAt = ms, confirmedAt = ms)
        queueSession(closed, lines, at)
        lines.forEach { line ->
            val item = current.getValue(line.itemId)!!
            if (line.action == TAKE) {
                items.update(item.copy(status = "HELD", holderUserId = session.openerUserId, updatedAt = ms, statusChangedAt = ms))
                queueItem(item.id, item.status, item.holderUserId, "HELD", session.openerUserId, session, TAKE, at)
            } else {
                items.update(item.copy(status = "AVAILABLE", holderUserId = null, updatedAt = ms, statusChangedAt = ms))
                queueItem(item.id, item.status, item.holderUserId, "AVAILABLE", null, session, "RETURN", at)
                val prev = line.prevHolderUserId
                if (prev != null && prev != session.openerUserId) {
                    log(
                        session.id, session.openerUserId, "RETURNED_BY_OTHER",
                        mapOf("itemId" to line.itemId, "prevHolderId" to prev), at,
                    )
                }
            }
        }
        sessions.update(closed)
        log(session.id, session.openerUserId, "SESSION_CONFIRMED", emptyMap(), at)
    }

    /** Inside a transaction. The one expiry path for close(Expired), open() and expireLeftovers(). */
    private suspend fun expireTx(session: SessionEntity, at: Instant, trigger: ExpiryTrigger) {
        val ms = at.toEpochMilli()
        val lines = sessions.lines(session.id)
        queueSession(session.copy(status = EXPIRED, closedAt = ms), lines, at)
        lines.filter { it.action == TAKE }.forEach { line ->
            val item = items.entity(line.itemId)
            if (item?.status == "AVAILABLE") {
                items.update(
                    item.copy(status = "UNVERIFIED", holderUserId = session.openerUserId, updatedAt = ms, statusChangedAt = ms),
                )
                queueItem(item.id, "AVAILABLE", null, "UNVERIFIED", session.openerUserId, session, "EXPIRE", at)
            } else {
                log(
                    session.id, null, "EXPIRE_ITEM_SKIPPED",
                    mapOf("itemId" to line.itemId, "status" to (item?.status ?: "UNKNOWN")), at,
                )
            }
        }
        sessions.update(session.copy(status = EXPIRED, closedAt = ms))
        log(session.id, null, "SESSION_EXPIRED", mapOf("trigger" to trigger.name), at)
    }

    /** Inside the closing transaction: the session record goes to the outbox before its item effects. */
    private suspend fun queueSession(closed: SessionEntity, lines: List<SessionItemEntity>, at: Instant) {
        db.appendOp(OpPayloads.SESSION_RECORDED, OpPayloads.sessionRecorded(closed, lines), closed.openerUserId, at.toEpochMilli())
    }

    private suspend fun queueItem(
        itemId: String, expectedStatus: String, expectedHolder: String?, newStatus: String, newHolder: String?,
        session: SessionEntity, reason: String, at: Instant,
    ) {
        val payload = OpPayloads.itemChanged(itemId, session.id, reason, expectedStatus, expectedHolder, newStatus, newHolder)
        db.appendOp(OpPayloads.ITEM_CHANGED, payload, session.openerUserId, at.toEpochMilli())
    }

    private suspend fun log(sessionId: String?, actorId: String?, event: String, details: Map<String, Any?>, at: Instant) {
        audit.insert(AuditLogEntity(sessionId = sessionId, actorUserId = actorId, eventType = event, details = jsonOf(details), createdAt = at.toEpochMilli()))
    }

    /** The phone's row in devices. Created with the database; made here only if it is somehow missing. */
    private suspend fun thisDeviceId(): String {
        deviceId?.let { return it }
        val dao = db.deviceDao()
        val id = dao.thisDevice()?.id
            ?: UUID.randomUUID().toString().also { dao.insert(DeviceEntity(it, "Supply room phone", clock.millis())) }
        deviceId = id
        return id
    }

    /** What triggered an expiry, recorded as "trigger" in the SESSION_EXPIRED audit row. */
    private enum class ExpiryTrigger { CLOSE, ORPHAN_ON_OPEN, ORPHAN_ON_START }

    private val SessionOutcome.dbValue: String
        get() = when (this) {
            SessionOutcome.Confirmed -> CONFIRMED
            SessionOutcome.Expired -> EXPIRED
            SessionOutcome.Cancelled -> CANCELLED
        }

    private companion object {
        const val OPEN = "OPEN"
        const val CONFIRMED = "CONFIRMED"
        const val EXPIRED = "EXPIRED"
        const val CANCELLED = "CANCELLED"
        const val TAKE = "TAKE"
    }
}
