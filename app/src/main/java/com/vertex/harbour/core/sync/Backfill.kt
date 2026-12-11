package com.vertex.harbour.core.sync

import androidx.room.withTransaction
import com.vertex.harbour.core.db.HarbourDatabase
import org.json.JSONObject

/**
 * Items made before sync existed have no ITEM_REGISTERED op, so Directus would never hear of them.
 * This queues one for each, carrying the item's current status, holder and removal, so it lands in
 * its final state (SERVER.md "Items made before the server"; no manual import). Safe to call before
 * every sync: it does its work once per database, and skips items that already have an op.
 * Returns how many were queued.
 */
suspend fun HarbourDatabase.backfillItems(at: Long): Int = withTransaction {
    val sync = syncDao()
    // Once per database: after that every new item gets its op when made, and items pulled from
    // Directus must not be sent back as if this phone had made them.
    if (sync.state().backfillDone) return@withTransaction 0
    sync.setBackfillDone()
    val queued = sync.payloadsOf(OpPayloads.ITEM_REGISTERED)
        .mapNotNull { runCatching { JSONObject(it).getString("item_id") }.getOrNull() }.toSet()
    val missing = itemDao().all().map { it.item }.filter { it.id !in queued }.sortedBy { it.code }
    missing.forEach { item ->
        val payload = JSONObject(OpPayloads.itemRegistered(item.id, item.code, item.name, item.productBarcode))
            .put("backfill", true)
            .put("status", item.status)
            .put("holder_cardholder_id", item.holderUserId ?: JSONObject.NULL)
            .put("status_changed_at", item.statusChangedAt)
            .put("is_deleted", item.isDeleted)
            .put("deleted_at", item.deletedAt ?: JSONObject.NULL)
            .put("deleted_by_cardholder_id", item.deletedByUserId ?: JSONObject.NULL)
            .put("deleted_reason", item.deletedReason ?: JSONObject.NULL)
            .put("deleted_note", item.deletedNote ?: JSONObject.NULL)
        // No actor: nobody did this; it records what the phone already had.
        appendOp(OpPayloads.ITEM_REGISTERED, payload.toString(), null, item.createdAt.coerceAtMost(at))
    }
    missing.size
}
