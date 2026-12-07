package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.IdCardEntity
import com.vertex.harbour.core.db.UserEntity
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import java.time.Clock
import java.util.UUID

sealed interface FirstAdminResult {
    /** [admin] and their card are saved; sign them in as admin. */
    data class Created(val admin: User) : FirstAdminResult

    /** Someone became admin first (or one already exists). Nothing was saved. */
    object AdminAlreadyExists : FirstAdminResult

    /** This card is already registered to someone. Nothing was saved. */
    object CardAlreadyRegistered : FirstAdminResult

    /** The name is blank. Nothing was saved. */
    object InvalidName : FirstAdminResult
}

/**
 * First-run setup (user decision, 2026-12-07): while no admin exists, the first unregistered card
 * tapped is offered the admin role, after a confirmation in the app.
 *
 * "No admin" counts admins of any status, so deactivating every admin never reopens setup to
 * whoever taps next.
 */
interface AdminSetup {
    /** True while no admin exists. Check it when a tapped card is unknown, to offer the admin role. */
    suspend fun needsFirstAdmin(): Boolean

    /**
     * After the user confirms: one transaction that re-checks no admin exists and the card is
     * unregistered, then saves an ACTIVE admin user, their ACTIVE card and a FIRST_ADMIN_CREATED
     * audit row.
     */
    suspend fun createFirstAdmin(uid: CardUid, name: String): FirstAdminResult
}

class RoomAdminSetup(
    private val db: HarbourDatabase,
    private val clock: Clock,
) : AdminSetup {

    private val users = db.userDao()

    override suspend fun needsFirstAdmin(): Boolean = users.adminCount() == 0

    override suspend fun createFirstAdmin(uid: CardUid, name: String): FirstAdminResult {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return FirstAdminResult.InvalidName

        return db.withTransaction {
            if (users.adminCount() > 0) return@withTransaction FirstAdminResult.AdminAlreadyExists
            if (users.cardCount(uid.value) > 0) return@withTransaction FirstAdminResult.CardAlreadyRegistered

            val now = clock.millis()
            val user = UserEntity(UUID.randomUUID().toString(), cleanName, "ADMIN", "ACTIVE", now)
            val card = IdCardEntity(UUID.randomUUID().toString(), user.id, uid.value, "ACTIVE", now)
            users.insertUser(user)
            users.insertCard(card)
            db.auditDao().insert(
                AuditLogEntity(
                    sessionId = null,
                    actorUserId = user.id,
                    eventType = "FIRST_ADMIN_CREATED",
                    details = jsonOf(mapOf("userId" to user.id, "cardId" to card.id)),
                    createdAt = now,
                ),
            )
            FirstAdminResult.Created(User(user.id, user.name, UserRole.Admin))
        }
    }
}
