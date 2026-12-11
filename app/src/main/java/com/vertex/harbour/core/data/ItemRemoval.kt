package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.ItemEntity
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.model.PersonNames
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.sync.OpPayloads
import com.vertex.harbour.core.sync.appendOp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock

/** Why an item can't be removed right now. */
sealed interface RemovalBlock {
    data class Held(val displayName: String) : RemovalBlock
    /** UNVERIFIED: a return is waiting to be confirmed or resolved. */
    data object BeingReturned : RemovalBlock
    data object InOpenSession : RemovalBlock
}

data class Removal(val at: Long, val reason: String, val note: String?)

/** An item as the admin "Remove an item" screen sees it. Removed items are found too. */
data class RemovableItem(
    val id: String,
    val code: String,
    val name: String,
    val status: String,
    /** Set when the item can't be removed now; null for removed items. */
    val block: RemovalBlock?,
    /** Set when the item is already removed. */
    val removed: Removal?,
)

sealed interface RemovalResult {
    data object Done : RemovalResult
    data class Blocked(val why: RemovalBlock) : RemovalResult
    /** Remove on a removed item, or restore on a kept one. Nothing changed. */
    data object AlreadyInState : RemovalResult
    data object NotFound : RemovalResult
}

/**
 * Admin soft delete and restore (Moe, SERVER.md "Phone-direct mode"). The row stays, the code is never
 * reused, and exports still list it. Each change queues ITEM_REMOVED / ITEM_RESTORED and writes an
 * audit row of the same name, in one transaction.
 */
/** One row of the Remove an item list. [holderName] is the short name, set while HELD or UNVERIFIED. */
data class ListedItem(
    val code: String,
    val name: String,
    val status: String,
    val holderName: String?,
    val removed: Boolean,
)

interface ItemRemoval {
    /** Every item, removed ones too, by name; updates as items change. */
    fun items(): Flow<List<ListedItem>>
    suspend fun find(code: String): RemovableItem?
    suspend fun remove(itemId: String, reason: String, note: String?, admin: User): RemovalResult
    suspend fun restore(itemId: String, admin: User): RemovalResult

    companion object {
        val REASONS = setOf("LOST", "BROKEN", "RETIRED", "OTHER")
        const val NOTE_MAX = 200
    }
}

class RoomItemRemoval(private val db: HarbourDatabase, private val clock: Clock) : ItemRemoval {
    private val items = db.itemDao()

    override fun items(): Flow<List<ListedItem>> = items.observeAll().map { rows ->
        rows.map {
            ListedItem(
                code = it.item.code,
                name = it.item.name,
                status = it.item.status,
                holderName = it.holderDisplayName?.takeIf(String::isNotBlank) ?: it.holderName,
                removed = it.item.isDeleted,
            )
        }
    }

    override suspend fun find(code: String): RemovableItem? {
        val row = items.findByCode(code.trim()) ?: return null
        val item = row.item
        return RemovableItem(
            id = item.id,
            code = item.code,
            name = item.name,
            status = item.status,
            block = if (item.isDeleted) null else blockOf(item, row.holderDisplayName, row.holderName),
            removed = if (item.isDeleted) Removal(item.deletedAt ?: 0, item.deletedReason.orEmpty(), item.deletedNote) else null,
        )
    }

    override suspend fun remove(itemId: String, reason: String, note: String?, admin: User): RemovalResult {
        require(admin.role == UserRole.Admin) { "Only an admin can remove items" }
        require(reason in ItemRemoval.REASONS) { "Unknown reason $reason" }
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        require(cleanNote == null || cleanNote.length <= ItemRemoval.NOTE_MAX) { "Note is too long" }
        require(reason != "OTHER" || cleanNote != null) { "OTHER needs a note" }

        return db.withTransaction {
            val item = items.entity(itemId) ?: return@withTransaction RemovalResult.NotFound
            if (item.isDeleted) return@withTransaction RemovalResult.AlreadyInState
            val holder = item.holderUserId?.let { db.userDao().user(it) }
            blockOf(item, holder?.displayName, holder?.name)?.let { return@withTransaction RemovalResult.Blocked(it) }

            val now = clock.millis()
            items.update(
                item.copy(
                    status = "UNAVAILABLE", statusChangedAt = now,
                    isDeleted = true, deletedAt = now, deletedByUserId = admin.id,
                    deletedReason = reason, deletedNote = cleanNote, updatedAt = now,
                ),
            )
            db.appendOp(OpPayloads.ITEM_REMOVED, OpPayloads.itemRemoved(item.id, item.status, reason, cleanNote), admin.id, now)
            log(admin, OpPayloads.ITEM_REMOVED, mapOf("itemId" to item.id, "code" to item.code, "prev_status" to item.status, "reason" to reason, "note" to cleanNote), now)
            RemovalResult.Done
        }
    }

    override suspend fun restore(itemId: String, admin: User): RemovalResult {
        require(admin.role == UserRole.Admin) { "Only an admin can restore items" }
        return db.withTransaction {
            val item = items.entity(itemId) ?: return@withTransaction RemovalResult.NotFound
            if (!item.isDeleted) return@withTransaction RemovalResult.AlreadyInState

            val now = clock.millis()
            items.update(
                item.copy(
                    // Back in stock either way: an admin restoring a MISSING item means it was found.
                    status = "AVAILABLE", statusChangedAt = now,
                    isDeleted = false, deletedAt = null, deletedByUserId = null,
                    deletedReason = null, deletedNote = null, updatedAt = now,
                ),
            )
            db.appendOp(OpPayloads.ITEM_RESTORED, OpPayloads.itemRestored(item.id), admin.id, now)
            log(admin, OpPayloads.ITEM_RESTORED, mapOf("itemId" to item.id, "code" to item.code), now)
            RemovalResult.Done
        }
    }

    private suspend fun blockOf(item: ItemEntity, holderDisplayName: String?, holderName: String?): RemovalBlock? = when {
        item.status == "HELD" -> RemovalBlock.Held(
            holderDisplayName?.takeIf { it.isNotBlank() } ?: PersonNames.displayName(holderName.orEmpty()),
        )
        item.status == "UNVERIFIED" -> RemovalBlock.BeingReturned
        items.inOpenSession(item.id) -> RemovalBlock.InOpenSession
        else -> null
    }

    private suspend fun log(admin: User, event: String, details: Map<String, Any?>, at: Long) {
        db.auditDao().insert(AuditLogEntity(sessionId = null, actorUserId = admin.id, eventType = event, details = jsonOf(details), createdAt = at))
    }
}
