package com.vertex.harbour.core.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

/** An item with its holder's name and role, for building [com.vertex.harbour.core.model.Item]. */
data class ItemWithHolder(
    @Embedded val item: ItemEntity,
    @ColumnInfo(name = "holder_name") val holderName: String?,
    @ColumnInfo(name = "holder_role") val holderRole: String?,
    @ColumnInfo(name = "holder_display_name") val holderDisplayName: String? = null,
    @ColumnInfo(name = "holder_greeting_name") val holderGreetingName: String? = null,
)

data class PersonWithHolds(
    @Embedded val user: UserEntity,
    val holds: Int,
)

data class CardWithUser(
    @ColumnInfo(name = "card_status") val cardStatus: String,
    @ColumnInfo(name = "user_status") val userStatus: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "user_name") val userName: String,
    @ColumnInfo(name = "user_role") val userRole: String,
    @ColumnInfo(name = "user_display_name") val userDisplayName: String = "",
    @ColumnInfo(name = "user_greeting_name") val userGreetingName: String = "",
)

private const val ITEM_WITH_HOLDER =
    "SELECT items.*, users.name AS holder_name, users.role AS holder_role, " +
        "users.display_name AS holder_display_name, users.greeting_name AS holder_greeting_name " +
        "FROM items LEFT JOIN users ON users.id = items.holder_user_id"

data class ItemCounts(
    val total: Int,
    val held: Int,
    val unverified: Int,
    val missing: Int,
)

@Dao
interface ItemDao {
    @Query(
        "SELECT COUNT(*) AS total, " +
            "COALESCE(SUM(status = 'HELD'), 0) AS held, " +
            "COALESCE(SUM(status = 'UNVERIFIED'), 0) AS unverified, " +
            "COALESCE(SUM(status = 'MISSING'), 0) AS missing FROM items WHERE is_deleted = 0",
    )
    suspend fun counts(): ItemCounts

    /** Ignoring case, like Directus: QR codes may be printed in any case. */
    @Query("$ITEM_WITH_HOLDER WHERE items.code = :code COLLATE NOCASE")
    suspend fun findByCode(code: String): ItemWithHolder?

    @Query("$ITEM_WITH_HOLDER WHERE items.id = :id")
    suspend fun findById(id: String): ItemWithHolder?

    /** Kept units only: removed items are hidden from scans and lists. */
    @Query("$ITEM_WITH_HOLDER WHERE items.product_barcode = :barcode AND items.is_deleted = 0 ORDER BY items.created_at, items.code")
    suspend fun unitsOfProduct(barcode: String): List<ItemWithHolder>

    @Query("SELECT COUNT(*) FROM items WHERE product_barcode = :barcode AND is_deleted = 0")
    suspend fun countUnitsOfProduct(barcode: String): Int

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun entity(id: String): ItemEntity?

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun entityById(id: String): ItemEntity?

    @Query("SELECT * FROM items WHERE code = :code COLLATE NOCASE")
    suspend fun entityByCode(code: String): ItemEntity?

    /** Every item, removed ones included (exports list them). */
    @Query("$ITEM_WITH_HOLDER ORDER BY items.code")
    suspend fun all(): List<ItemWithHolder>

    /** Every item, removed ones too, kept up to date: the Remove an item list. */
    @Query("$ITEM_WITH_HOLDER ORDER BY items.name COLLATE NOCASE, items.code")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<ItemWithHolder>>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM session_items JOIN sessions ON sessions.id = session_items.session_id " +
            "WHERE session_items.item_id = :itemId AND sessions.status = 'OPEN')",
    )
    suspend fun inOpenSession(itemId: String): Boolean

    @Insert
    suspend fun insert(item: ItemEntity)

    @Update
    suspend fun update(item: ItemEntity)
}

@Dao
interface UserDao {
    @Query(
        "SELECT id_cards.status AS card_status, users.status AS user_status, users.id AS user_id, " +
            "users.name AS user_name, users.role AS user_role, " +
            "users.display_name AS user_display_name, users.greeting_name AS user_greeting_name " +
            "FROM id_cards JOIN users ON users.id = id_cards.user_id WHERE id_cards.uid = :uid",
    )
    suspend fun cardWithUser(uid: String): CardWithUser?

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun user(id: String): UserEntity?

    /** People for the admin People screen, with how many items each holds (held or unverified). */
    @Query(
        "SELECT users.*, (SELECT COUNT(*) FROM items WHERE items.holder_user_id = users.id) AS holds " +
            "FROM users WHERE display_name LIKE '%' || :query || '%' OR name LIKE '%' || :query || '%' " +
            "ORDER BY display_name COLLATE NOCASE, id LIMIT 200",
    )
    suspend fun people(query: String): List<PersonWithHolds>

    @Query("SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND status = 'ACTIVE'")
    suspend fun activeAdminCount(): Int

    @Query("UPDATE users SET role = :role, status = :status, updated_at = :at WHERE id = :id")
    suspend fun setRoleAndStatus(id: String, role: String, status: String, at: Long)

    @Insert
    suspend fun insertUser(user: UserEntity)

    @Insert
    suspend fun insertCard(card: IdCardEntity)
}

@Dao
interface DeviceDao {
    @Query("SELECT * FROM devices ORDER BY rowid LIMIT 1")
    suspend fun thisDevice(): DeviceEntity?

    @Insert
    suspend fun insert(device: DeviceEntity)
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun session(id: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE status = 'OPEN' AND device_id = :deviceId")
    suspend fun openOnDevice(deviceId: String): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE status = 'OPEN'")
    suspend fun allOpen(): List<SessionEntity>

    /** "Needs review": expired and not resolved by an admin yet. Oldest first. */
    @Query("SELECT * FROM sessions WHERE status = 'EXPIRED' AND resolution IS NULL ORDER BY closed_at, rowid")
    suspend fun expiredUnresolved(): List<SessionEntity>

    @Query("SELECT COUNT(*) FROM sessions WHERE status = 'EXPIRED' AND resolution IS NULL")
    fun expiredUnresolvedCount(): kotlinx.coroutines.flow.Flow<Int>

    @Insert
    suspend fun insert(session: SessionEntity)

    @Update
    suspend fun update(session: SessionEntity)

    @Query("SELECT * FROM session_items WHERE session_id = :sessionId ORDER BY scanned_at, rowid")
    suspend fun lines(sessionId: String): List<SessionItemEntity>

    @Insert
    suspend fun insertLine(line: SessionItemEntity)

    @Update
    suspend fun updateLine(line: SessionItemEntity)

    @Query("DELETE FROM session_items WHERE session_id = :sessionId AND item_id IN (:itemIds)")
    suspend fun deleteLines(sessionId: String, itemIds: List<String>)
}

@Dao
interface AuditDao {
    @Insert
    suspend fun insert(entry: AuditLogEntity): Long

    @Query("SELECT * FROM audit_log WHERE event_type = :eventType ORDER BY created_at DESC, id DESC LIMIT 1")
    suspend fun latest(eventType: String): AuditLogEntity?

    @Query("SELECT * FROM audit_log ORDER BY id")
    suspend fun all(): List<AuditLogEntity>
}

@Dao
interface LabelDao {
    @Query("UPDATE label_counter SET last_value = last_value + 1 WHERE prefix = 'INV'")
    suspend fun increment(): Int

    @Query("SELECT last_value FROM label_counter WHERE prefix = 'INV'")
    suspend fun lastValue(): Long?
}
