package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.ItemEntity
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.model.PersonNames
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.sync.appendOp
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock

/** An expired session waiting for an admin, with the items it left UNVERIFIED that are still that way. */
data class ExpiredSessionView(
    val sessionId: String,
    val opener: User,
    val expiredAt: Long,
    val items: List<ItemEntity>,
)

/** CONFIRMED: the opener has them. RESTORED: they never left. MISSING: they're gone. */
enum class Resolution { CONFIRMED, RESTORED, MISSING }

/**
 * Admin resolution of expired sessions, on this phone (handoff "Expired session resolution").
 * Only items still UNVERIFIED under the opener are touched; anything scanned back since is left alone.
 */
interface ExpiredSessions {
    val count: Flow<Int>
    suspend fun list(): List<ExpiredSessionView>

    /** False if the session was already resolved (or isn't expired): nothing changed. */
    suspend fun resolve(sessionId: String, resolution: Resolution, admin: User): Boolean
}

class RoomExpiredSessions(private val db: HarbourDatabase, private val clock: Clock) : ExpiredSessions {
    private val sessions = db.sessionDao()
    private val items = db.itemDao()

    override val count: Flow<Int> = sessions.expiredUnresolvedCount()

    override suspend fun list(): List<ExpiredSessionView> = db.withTransaction {
        sessions.expiredUnresolved().map { s ->
            val opener = db.userDao().user(s.openerUserId)
            ExpiredSessionView(
                sessionId = s.id,
                opener = opener?.toModel()
                    ?: User(s.openerUserId, PersonNames.FALLBACK, UserRole.Regular),
                expiredAt = s.closedAt ?: s.expiresAt,
                items = stillUnverified(s.id, s.openerUserId),
            )
        }
    }

    override suspend fun resolve(sessionId: String, resolution: Resolution, admin: User): Boolean {
        require(admin.role == UserRole.Admin) { "Only an admin can resolve sessions" }
        return db.withTransaction {
            val session = sessions.session(sessionId)
            if (session == null || session.status != "EXPIRED" || session.resolution != null) return@withTransaction false
            val now = clock.millis()
            val affected = stillUnverified(sessionId, session.openerUserId)

            // The op carries what the phone saw, so the server can spot a conflict.
            val expected = JSONArray(affected.map {
                JSONObject().put("item_id", it.id).put("expected_status", it.status).put("expected_holder", it.holderUserId ?: JSONObject.NULL)
            })
            db.appendOp(
                "SESSION_RESOLVE",
                JSONObject().put("session_id", sessionId).put("resolution", resolution.name).put("items", expected).toString(),
                admin.id, now,
            )

            affected.forEach { item ->
                items.update(
                    when (resolution) {
                        Resolution.CONFIRMED -> item.copy(status = "HELD")
                        Resolution.RESTORED -> item.copy(status = "AVAILABLE", holderUserId = null)
                        Resolution.MISSING -> item.copy(status = "MISSING", holderUserId = null)
                    }.copy(updatedAt = now, statusChangedAt = now),
                )
            }
            sessions.update(
                session.copy(
                    status = if (resolution == Resolution.CONFIRMED) "CONFIRMED" else "EXPIRED",
                    confirmedAt = if (resolution == Resolution.CONFIRMED) now else session.confirmedAt,
                    resolvedByUserId = admin.id,
                    resolution = resolution.name,
                ),
            )
            db.auditDao().insert(
                AuditLogEntity(
                    sessionId = sessionId, actorUserId = admin.id, eventType = "SESSION_RESOLVED",
                    details = jsonOf(mapOf("resolution" to resolution.name, "itemIds" to affected.joinToString(",") { it.id })),
                    createdAt = now,
                ),
            )
            true
        }
    }

    /** TAKE lines of the session whose item is still UNVERIFIED under the opener. */
    private suspend fun stillUnverified(sessionId: String, openerId: String): List<ItemEntity> =
        sessions.lines(sessionId).filter { it.action == "TAKE" }.mapNotNull { items.entity(it.itemId) }
            .filter { it.status == "UNVERIFIED" && it.holderUserId == openerId }
}
