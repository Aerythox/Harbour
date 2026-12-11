package com.vertex.harbour.core.sync

import com.vertex.harbour.core.db.SessionEntity
import com.vertex.harbour.core.db.SessionItemEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Op types and payloads, matching the Harbour server's sync service (backend domain/Sync).
 * Field names are the server's snake_case; times are epoch millis.
 */
object OpPayloads {
    const val SESSION_RECORDED = "SESSION_RECORDED"
    const val ITEM_CHANGED = "ITEM_CHANGED"
    const val ITEM_REGISTERED = "ITEM_REGISTERED"
    const val ITEM_REMOVED = "ITEM_REMOVED"
    const val ITEM_RESTORED = "ITEM_RESTORED"

    /** A closed session (CONFIRMED / EXPIRED / CANCELLED) and its lines. Item effects follow as ITEM_CHANGED. */
    fun sessionRecorded(session: SessionEntity, lines: List<SessionItemEntity>): String = JSONObject()
        .put("session_id", session.id)
        .put("outcome", session.status)
        .put("opener_cardholder_id", session.openerUserId)
        .put("opened_at", session.openedAt)
        .put("expires_at", session.expiresAt)
        .put("closed_at", session.closedAt ?: JSONObject.NULL)
        .put("lines", JSONArray(lines.map { line ->
            JSONObject()
                .put("id", line.id)
                .put("item_id", line.itemId)
                .put("action", line.action)
                .put("status_at_scan", line.statusAtScan)
                .put("prev_holder_cardholder_id", line.prevHolderUserId ?: JSONObject.NULL)
                .put("scanned_at", line.scannedAt)
        }))
        .toString()

    /**
     * One item's change, with the state the phone saw before it. The server compares
     * expected_* with its own copy; a difference makes the op a CONFLICT and leaves the item alone.
     */
    fun itemChanged(
        itemId: String,
        sessionId: String?,
        reason: String,
        expectedStatus: String,
        expectedHolder: String?,
        newStatus: String,
        newHolder: String?,
    ): String = JSONObject()
        .put("item_id", itemId)
        .put("session_id", sessionId ?: JSONObject.NULL)
        .put("reason", reason)
        .put("expected_status", expectedStatus)
        .put("expected_holder", expectedHolder ?: JSONObject.NULL)
        .put("new_status", newStatus)
        .put("new_holder", newHolder ?: JSONObject.NULL)
        .toString()

    fun itemRegistered(itemId: String, code: String, name: String, productBarcode: String?): String = JSONObject()
        .put("item_id", itemId)
        .put("code", code)
        .put("name", name)
        .put("product_barcode", productBarcode ?: JSONObject.NULL)
        .toString()

    /** Admin soft delete. The item must still be [expectedStatus] (AVAILABLE or MISSING) with no holder. */
    fun itemRemoved(itemId: String, expectedStatus: String, reason: String, note: String?): String = JSONObject()
        .put("item_id", itemId)
        .put("expected_status", expectedStatus)
        .put("prev_status", expectedStatus)
        .put("expected_holder", JSONObject.NULL)
        .put("reason", reason)
        .put("note", note ?: JSONObject.NULL)
        .toString()

    /** Admin undo of [itemRemoved]: clears the removal fields; status is unchanged. */
    fun itemRestored(itemId: String): String = JSONObject().put("item_id", itemId).toString()
}
