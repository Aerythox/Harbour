package com.vertex.harbour.core.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// Harbour's on-device schema (owner: Moe). See Harbour/Docs/database/README.md.
//
// Conventions, kept so the schema can later move to a server database unchanged:
//  - ids are TEXT UUIDs made on the phone (audit_log.id is the only INTEGER key)
//  - times are INTEGER epoch millis, UTC
//  - enum values are TEXT in UPPER_CASE; allowed values are enforced by triggers in [SchemaRules]
//    because Room cannot declare CHECK constraints.

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** USER | ADMIN */
    val role: String,
    /** ACTIVE | INACTIVE */
    val status: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "id_cards",
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["user_id"])],
    indices = [Index(value = ["uid"], unique = true), Index("user_id")],
)
data class IdCardEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "user_id") val userId: String,
    /** NFC UID, uppercase hex, e.g. 04A1B2C3. */
    val uid: String,
    /** ACTIVE | LOST | REVOKED */
    val status: String,
    @ColumnInfo(name = "issued_at") val issuedAt: Long,
)

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long?,
)

@Entity(
    tableName = "items",
    foreignKeys = [ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["holder_user_id"])],
    indices = [
        Index(value = ["code"], unique = true),
        Index("product_barcode"),
        Index("holder_user_id"),
        Index("status"),
    ],
)
data class ItemEntity(
    @PrimaryKey val id: String,
    /** The unit's Harbour label, always INV-NNNNNN (trigger-enforced). What gets scanned in sessions. */
    val code: String,
    /** Optional store barcode, reference only: prefills names and counts "you already have 3". Not unique. */
    @ColumnInfo(name = "product_barcode") val productBarcode: String?,
    val name: String,
    /** AVAILABLE | HELD | UNVERIFIED | MISSING */
    val status: String,
    /** Set only when status is HELD or UNVERIFIED (trigger-enforced). */
    @ColumnInfo(name = "holder_user_id") val holderUserId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** Last change of status or holder only; the export's "since" column. */
    @ColumnInfo(name = "status_changed_at") val statusChangedAt: Long,
)

@Entity(
    tableName = "sessions",
    foreignKeys = [
        ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["opener_user_id"]),
        ForeignKey(entity = DeviceEntity::class, parentColumns = ["id"], childColumns = ["device_id"]),
        ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["resolved_by_user_id"]),
    ],
    indices = [Index("opener_user_id"), Index("device_id"), Index("resolved_by_user_id"), Index("status")],
)
data class SessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "opener_user_id") val openerUserId: String,
    @ColumnInfo(name = "device_id") val deviceId: String,
    /** OPEN | CONFIRMED | EXPIRED | CANCELLED */
    val status: String,
    @ColumnInfo(name = "opened_at") val openedAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    /** When the session left OPEN, for any outcome. */
    @ColumnInfo(name = "closed_at") val closedAt: Long?,
    /** When it was confirmed; "late" is derived as confirmed_at > expires_at. */
    @ColumnInfo(name = "confirmed_at") val confirmedAt: Long?,
    @ColumnInfo(name = "resolved_by_user_id") val resolvedByUserId: String?,
    /** CONFIRMED | RESTORED | MISSING, set by an admin resolution. */
    val resolution: String?,
)

@Entity(
    tableName = "session_items",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["item_id"]),
        ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["prev_holder_user_id"]),
    ],
    indices = [
        Index(value = ["session_id", "item_id"], unique = true),
        Index("item_id"),
        Index("prev_holder_user_id"),
    ],
)
data class SessionItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    /** TAKE | RETURN */
    val action: String,
    /** The item's status when scanned; confirm refuses if it has changed since. */
    @ColumnInfo(name = "status_at_scan") val statusAtScan: String,
    /** Who held the item when scanned (returns). */
    @ColumnInfo(name = "prev_holder_user_id") val prevHolderUserId: String?,
    @ColumnInfo(name = "scanned_at") val scannedAt: Long,
)

@Entity(
    tableName = "audit_log",
    foreignKeys = [
        ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["session_id"]),
        ForeignKey(entity = UserEntity::class, parentColumns = ["id"], childColumns = ["actor_user_id"]),
    ],
    indices = [Index("session_id"), Index("actor_user_id"), Index(value = ["event_type", "created_at"])],
)
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "session_id") val sessionId: String?,
    @ColumnInfo(name = "actor_user_id") val actorUserId: String?,
    @ColumnInfo(name = "event_type") val eventType: String,
    /** JSON object. */
    val details: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Source of INV-000001 label numbers. One row, prefix 'INV'. */
@Entity(tableName = "label_counter")
data class LabelCounterEntity(
    @PrimaryKey val prefix: String,
    @ColumnInfo(name = "last_value") val lastValue: Long,
)
