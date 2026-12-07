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
)

data class CardWithUser(
    @ColumnInfo(name = "card_status") val cardStatus: String,
    @ColumnInfo(name = "user_status") val userStatus: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "user_name") val userName: String,
    @ColumnInfo(name = "user_role") val userRole: String,
)

private const val ITEM_WITH_HOLDER =
    "SELECT items.*, users.name AS holder_name, users.role AS holder_role " +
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
            "COALESCE(SUM(status = 'MISSING'), 0) AS missing FROM items",
    )
    suspend fun counts(): ItemCounts

    @Query("$ITEM_WITH_HOLDER WHERE items.code = :code")
    suspend fun findByCode(code: String): ItemWithHolder?

    @Query("$ITEM_WITH_HOLDER WHERE items.id = :id")
    suspend fun findById(id: String): ItemWithHolder?

    @Query("$ITEM_WITH_HOLDER WHERE items.product_barcode = :barcode ORDER BY items.created_at, items.code")
    suspend fun unitsOfProduct(barcode: String): List<ItemWithHolder>

    @Query("SELECT COUNT(*) FROM items WHERE product_barcode = :barcode")
    suspend fun countUnitsOfProduct(barcode: String): Int

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun entity(id: String): ItemEntity?

    @Query("SELECT * FROM items WHERE code = :code")
    suspend fun entityByCode(code: String): ItemEntity?

    @Query("$ITEM_WITH_HOLDER ORDER BY items.code")
    suspend fun all(): List<ItemWithHolder>

    @Insert
    suspend fun insert(item: ItemEntity)

    @Update
    suspend fun update(item: ItemEntity)
}

@Dao
interface UserDao {
    @Query(
        "SELECT id_cards.status AS card_status, users.status AS user_status, users.id AS user_id, " +
            "users.name AS user_name, users.role AS user_role " +
            "FROM id_cards JOIN users ON users.id = id_cards.user_id WHERE id_cards.uid = :uid",
    )
    suspend fun cardWithUser(uid: String): CardWithUser?

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun user(id: String): UserEntity?

    /** Admins of any status: a deactivated admin still counts, so first-admin setup never reopens. */
    @Query("SELECT COUNT(*) FROM users WHERE role = 'ADMIN'")
    suspend fun adminCount(): Int

    @Query("SELECT COUNT(*) FROM id_cards WHERE uid = :uid")
    suspend fun cardCount(uid: String): Int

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
