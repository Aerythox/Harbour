package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.dbValue
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.sync.appendOp
import org.json.JSONObject
import java.time.Clock

data class Person(val user: User, val active: Boolean, val holdsItems: Int)

sealed interface PersonChange {
    data object Saved : PersonChange

    /** The last active admin can't be demoted or switched off. Nothing changed. */
    data object LastAdmin : PersonChange
    data object NotFound : PersonChange
}

/** Admin People: role and active only (SERVER.md "Phone admin"). Short names only; no full names here. */
interface PeopleDirectory {
    suspend fun search(query: String): List<Person>
    suspend fun activeAdminCount(): Int
    suspend fun set(personId: String, role: UserRole, active: Boolean, admin: User): PersonChange
}

class RoomPeopleDirectory(private val db: HarbourDatabase, private val clock: Clock) : PeopleDirectory {
    private val users = db.userDao()

    override suspend fun search(query: String): List<Person> =
        users.people(query.trim()).map { Person(it.user.toModel(), it.user.status == "ACTIVE", it.holds) }

    override suspend fun activeAdminCount(): Int = users.activeAdminCount()

    override suspend fun set(personId: String, role: UserRole, active: Boolean, admin: User): PersonChange {
        require(admin.role == UserRole.Admin) { "Only an admin can change people" }
        return db.withTransaction {
            val before = users.user(personId) ?: return@withTransaction PersonChange.NotFound
            val newRole = role.dbValue
            val newStatus = if (active) "ACTIVE" else "INACTIVE"
            if (before.role == newRole && before.status == newStatus) return@withTransaction PersonChange.Saved

            val wasActiveAdmin = before.role == "ADMIN" && before.status == "ACTIVE"
            val staysActiveAdmin = newRole == "ADMIN" && newStatus == "ACTIVE"
            if (wasActiveAdmin && !staysActiveAdmin && users.activeAdminCount() <= 1) return@withTransaction PersonChange.LastAdmin

            val now = clock.millis()
            users.setRoleAndStatus(personId, newRole, newStatus, now)
            val payload = JSONObject().put("cardholder_id", personId)
            if (before.role != newRole) {
                payload.put("role", newRole)
                log(admin, "PERSON_ROLE_CHANGED", mapOf("personId" to personId, "from" to before.role, "to" to newRole), now)
            }
            if (before.status != newStatus) {
                payload.put("status", newStatus)
                log(admin, "PERSON_STATUS_CHANGED", mapOf("personId" to personId, "from" to before.status, "to" to newStatus), now)
            }
            db.appendOp("PERSON_SET", payload.toString(), admin.id, now)
            PersonChange.Saved
        }
    }

    private suspend fun log(admin: User, event: String, details: Map<String, Any?>, at: Long) {
        db.auditDao().insert(AuditLogEntity(sessionId = null, actorUserId = admin.id, eventType = event, details = jsonOf(details), createdAt = at))
    }
}
