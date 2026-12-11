package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.config.HarbourTables

import com.vertex.harbour.core.db.TagCodes
import com.vertex.harbour.core.sync.OpResult
import com.vertex.harbour.core.sync.SyncOp
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.Instant

/**
 * What each phone op does to Harbour's own collections (SERVER.md "Phone-direct mode", ported from the backend's
 * Sync.kt.wip so the Harbour server can take it over later). Directus has no multi-table
 * transactions, so every effect is safe to apply twice: rows with our own ids or unique keys are
 * created and a [DuplicateKey] means "already there". The caller writes the sync_ops ledger row last.
 *
 * Items registered before sync existed reach Directus through a later backfill ITEM_REGISTERED that
 * carries their current state, so an op about an item Directus doesn't know yet changes nothing and
 * counts as applied: the backfill brings the item in its final state.
 */
class DirectusRules(private val db: DirectusApi, private val clock: Clock, tables: HarbourTables) {
    // Harbour's own collections, named by the company's table prefix (harbour-company.json).
    private val ITEMS = tables.items
    private val SESSIONS = tables.sessions
    private val LINES = tables.sessionItems
    private val AUDIT = tables.audit
    private val BLOCKS = tables.labelBlocks
    private val PEOPLE = tables.people


    data class Applied(val result: OpResult, val conflict: JSONObject? = null, val reason: String? = null)

    suspend fun apply(deviceId: String, op: SyncOp): Applied = try {
        val p = JSONObject(op.payload)
        val audit = Audit(op)
        when (op.type) {
            "SESSION_RECORDED" -> recordSession(deviceId, op, p, audit)
            "ITEM_CHANGED" -> changeItem(op, p, audit)
            "ITEM_REGISTERED" -> registerItem(deviceId, op, p, audit)
            "SESSION_RESOLVE" -> resolveSession(op, p, audit)
            "PERSON_SET" -> setPerson(op, p, audit)
            "ITEM_REMOVED" -> removeItem(op, p, audit)
            "ITEM_RESTORED" -> restoreItem(op, p, audit)
            else -> Applied(OpResult.REJECTED, reason = "Unknown op type ${op.type}")
        }
    } catch (e: Invalid) {
        Applied(OpResult.REJECTED, reason = e.message)
    } catch (e: org.json.JSONException) {
        Applied(OpResult.REJECTED, reason = "Bad payload")
    }

    /** A closed session and its lines, stored as evidence. Item effects come as ITEM_CHANGED. */
    private suspend fun recordSession(deviceId: String, op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val id = p.need("session_id")
        val outcome = p.need("outcome").oneOf(CLOSED)
        val closedAt = p.needLong("closed_at")
        createOnce(SESSIONS, obj(
            "id" to id, "opener_cardholder_id" to p.need("opener_cardholder_id"), "device_id" to deviceId,
            "status" to outcome, "opened_at" to iso(p.needLong("opened_at")), "expires_at" to iso(p.needLong("expires_at")),
            "closed_at" to iso(closedAt), "confirmed_at" to if (outcome == "CONFIRMED") iso(closedAt) else null,
        ))
        val lines = p.optJSONArray("lines") ?: JSONArray()
        for (i in 0 until lines.length()) {
            val line = lines.getJSONObject(i)
            val itemId = line.need("item_id")
            createOnce(LINES, obj(
                "id" to line.need("id"), "session_id" to id, "item_id" to itemId,
                "action" to line.need("action").oneOf(ACTIONS), "status_at_scan" to line.need("status_at_scan").oneOf(STATUSES),
                "prev_holder_cardholder_id" to line.str("prev_holder_cardholder_id"),
                "scanned_at" to iso(line.needLong("scanned_at")), "line_key" to "$id:$itemId",
            ))
        }
        audit.write(id, "SESSION_$outcome", obj("source" to "sync"))
        return Applied(OpResult.APPLIED)
    }

    /** One custody change. The first applied wins: if Directus differs from what the phone saw, CONFLICT. */
    private suspend fun changeItem(op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val item = item(p.need("item_id")) ?: return Applied(OpResult.APPLIED) // backfill brings it
        val newStatus = p.need("new_status").oneOf(STATUSES)
        val newHolder = p.str("new_holder")
        if ((newHolder != null) != (newStatus in HOLDING)) throw Invalid("Holder must be set exactly for HELD or UNVERIFIED")
        if (item.status == newStatus && item.holder == newHolder) return Applied(OpResult.APPLIED) // already applied
        if (item.removed || item.status != p.need("expected_status") || item.holder != p.str("expected_holder")) {
            audit.write(p.str("session_id"), "SYNC_CONFLICT", obj("itemId" to item.id))
            return Applied(OpResult.CONFLICT, conflict(op, item, newStatus))
        }
        db.update(ITEMS, item.id, obj(
            "status" to newStatus, "holder_cardholder_id" to newHolder,
            "updated_at" to now(), "status_changed_at" to iso(op.occurredAt),
        ))
        val expectedHolder = p.str("expected_holder")
        if (p.str("reason") == "RETURN" && expectedHolder != null && expectedHolder != op.actorCardholderId) {
            audit.write(p.str("session_id"), "RETURNED_BY_OTHER", obj("itemId" to item.id, "prevHolderId" to expectedHolder))
        }
        return Applied(OpResult.APPLIED)
    }

    /**
     * Registration with a code from a block leased to this phone. A backfill (item made before sync)
     * also carries the item's current status, holder and removal, so it lands in its final state.
     */
    private suspend fun registerItem(deviceId: String, op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val id = p.need("item_id")
        val code = p.need("code")
        // An INV label from a block leased to this phone, or a QR tag code (user, 2026-12-11).
        val isLabel = CODE.matches(code)
        if (isLabel) {
            val number = code.substringAfter('-').toLong()
            val leased = db.list(BLOCKS, where(
                "device_id" to eq(deviceId), "prefix" to eq(PREFIX),
                "first_value" to obj("_lte" to number), "last_value" to obj("_gte" to number),
            ), fields = listOf("block_key"), limit = 1)
            if (leased.isEmpty()) throw Invalid("Label not leased to this phone")
        } else {
            TagCodes.problem(code)?.let { throw Invalid("Bad QR code: $it") }
        }
        val name = p.need("name").trim().ifEmpty { throw Invalid("Blank name") }
        val barcode = p.str("product_barcode")
        if (barcode != null && (barcode.isBlank() || barcode != barcode.trim() || barcode.startsWith("$PREFIX-"))) throw Invalid("Bad store barcode")

        // Directus compares codes ignoring case. Our own id there means a retry: already done.
        val existing = itemIdWithCode(code)
        if (existing != null && existing != id) return codeTaken(code, existing, isLabel)
        if (existing == null) {
            val status = p.str("status")?.oneOf(STATUSES) ?: "AVAILABLE"
            val holder = p.str("holder_cardholder_id")
            if ((holder != null) != (status in HOLDING)) throw Invalid("Holder must be set exactly for HELD or UNVERIFIED")
            val removed = p.optBoolean("is_deleted", false)
            createItemOnce(code, id, isLabel, obj(
                "id" to id, "code" to code, "product_barcode" to barcode, "name" to name,
                "status" to status, "holder_cardholder_id" to holder,
                "created_at" to iso(op.occurredAt), "updated_at" to now(),
                "status_changed_at" to iso(p.optLong("status_changed_at", op.occurredAt)),
                "is_deleted" to removed,
                "deleted_at" to if (removed) iso(p.needLong("deleted_at")) else null,
                "deleted_by_cardholder_id" to if (removed) p.str("deleted_by_cardholder_id") else null,
                "deleted_reason" to if (removed) p.need("deleted_reason").oneOf(REASONS) else null,
                "deleted_note" to if (removed) p.str("deleted_note") else null,
            ))?.let { return it }
        }
        audit.write(null, "ITEM_REGISTERED", obj("itemId" to id, "code" to code, "backfill" to p.optBoolean("backfill", false)))
        return Applied(OpResult.APPLIED)
    }

    /** Admin resolution of an expired session. All items are checked before anything is written. */
    private suspend fun resolveSession(op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val sessionId = p.need("session_id")
        val resolution = p.need("resolution").oneOf(setOf("CONFIRMED", "RESTORED", "MISSING"))
        val session = db.list(SESSIONS, where("id" to eq(sessionId)), limit = 1).firstOrNull()
        val opener = session?.str("opener_cardholder_id")
        val wanted = p.optJSONArray("items") ?: JSONArray()

        val changes = mutableListOf<Pair<ItemRow, Pair<String, String?>>>()
        for (i in 0 until wanted.length()) {
            val w = wanted.getJSONObject(i)
            val item = item(w.need("item_id")) ?: continue // backfill brings it
            val target = when (resolution) {
                "CONFIRMED" -> "HELD" to (w.str("expected_holder") ?: opener)
                "RESTORED" -> "AVAILABLE" to null
                else -> "MISSING" to null
            }
            if (item.status == target.first && item.holder == target.second) continue // already applied
            if (item.removed || item.status != w.need("expected_status") || item.holder != w.str("expected_holder")) {
                audit.write(sessionId, "SYNC_CONFLICT", obj("itemId" to item.id))
                return Applied(OpResult.CONFLICT, conflict(op, item, target.first))
            }
            changes += item to target
        }
        val at = now()
        for ((item, target) in changes) {
            db.update(ITEMS, item.id, obj(
                "status" to target.first, "holder_cardholder_id" to target.second,
                "updated_at" to at, "status_changed_at" to iso(op.occurredAt),
            ))
        }
        if (session != null) {
            db.update(SESSIONS, sessionId, obj(
                "status" to if (resolution == "CONFIRMED") "CONFIRMED" else session.str("status"),
                "confirmed_at" to if (resolution == "CONFIRMED") iso(op.occurredAt) else session.str("confirmed_at"),
                "resolved_by_cardholder_id" to op.actorCardholderId, "resolution" to resolution,
            ))
        }
        audit.write(sessionId, "SESSION_RESOLVED", obj("resolution" to resolution, "itemIds" to JSONArray(changes.map { it.first.id })))
        return Applied(OpResult.APPLIED)
    }

    /** Admin People: role and/or status. A person with no row is USER and ACTIVE. */
    private suspend fun setPerson(op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val id = p.need("cardholder_id")
        val role = p.str("role")?.oneOf(setOf("USER", "ADMIN"))
        val status = p.str("status")?.oneOf(setOf("ACTIVE", "INACTIVE"))
        val at = now()
        val existing = db.list(PEOPLE, where("cardholder_id" to eq(id)), limit = 1).firstOrNull()
        if (existing == null) {
            try {
                db.create(PEOPLE, obj(
                    "cardholder_id" to id, "role" to (role ?: "USER"), "status" to (status ?: "ACTIVE"),
                    "created_at" to at, "updated_at" to at,
                ))
            } catch (e: DuplicateKey) {
                db.update(PEOPLE, id, personChange(role, status, at))
            }
        } else {
            db.update(PEOPLE, id, personChange(role, status, at))
        }
        role?.let { audit.write(null, "PERSON_ROLE_CHANGED", obj("personId" to id, "to" to it)) }
        status?.let { audit.write(null, "PERSON_STATUS_CHANGED", obj("personId" to id, "to" to it)) }
        return Applied(OpResult.APPLIED)
    }

    private fun personChange(role: String?, status: String?, at: String) = JSONObject().apply {
        role?.let { put("role", it) }
        status?.let { put("status", it) }
        put("updated_at", at)
    }

    /** Admin soft delete: only an AVAILABLE or MISSING item with no holder. */
    private suspend fun removeItem(op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val item = item(p.need("item_id")) ?: return Applied(OpResult.APPLIED) // backfill brings it removed
        if (item.removed) return Applied(OpResult.APPLIED)
        val reason = p.need("reason").oneOf(REASONS)
        val note = p.str("note")?.trim()?.takeIf { it.isNotEmpty() }
        if (note != null && note.length > NOTE_MAX) throw Invalid("Note too long")
        if (reason == "OTHER" && note == null) throw Invalid("OTHER needs a note")
        if (item.status !in setOf("AVAILABLE", "MISSING") || item.holder != null || item.status != p.need("expected_status")) {
            audit.write(null, "SYNC_CONFLICT", obj("itemId" to item.id))
            return Applied(OpResult.CONFLICT, conflict(op, item, "REMOVED"))
        }
        db.update(ITEMS, item.id, obj(
            "status" to "UNAVAILABLE", "status_changed_at" to iso(op.occurredAt),
            "is_deleted" to true, "deleted_at" to iso(op.occurredAt), "deleted_by_cardholder_id" to op.actorCardholderId,
            "deleted_reason" to reason, "deleted_note" to note, "updated_at" to now(),
        ))
        audit.write(null, "ITEM_REMOVED", obj("itemId" to item.id, "prev_status" to item.status, "reason" to reason, "note" to note))
        return Applied(OpResult.APPLIED)
    }

    private suspend fun restoreItem(op: SyncOp, p: JSONObject, audit: Audit): Applied {
        val item = item(p.need("item_id")) ?: return Applied(OpResult.APPLIED)
        if (!item.removed) return Applied(OpResult.APPLIED)
        db.update(ITEMS, item.id, obj(
            "status" to "AVAILABLE", "status_changed_at" to iso(op.occurredAt),
            "is_deleted" to false, "deleted_at" to null, "deleted_by_cardholder_id" to null,
            "deleted_reason" to null, "deleted_note" to null, "updated_at" to now(),
        ))
        audit.write(null, "ITEM_RESTORED", obj("itemId" to item.id))
        return Applied(OpResult.APPLIED)
    }

    // --- helpers ---

    private data class ItemRow(val id: String, val status: String, val holder: String?, val removed: Boolean, val changedAt: String?)

    private suspend fun item(id: String): ItemRow? =
        db.list(ITEMS, where("id" to eq(id)), fields = listOf("id", "status", "holder_cardholder_id", "is_deleted", "status_changed_at"), limit = 1)
            .firstOrNull()?.let {
                ItemRow(it.str("id")!!, it.str("status")!!, it.str("holder_cardholder_id"), it.bool("is_deleted"), it.str("status_changed_at"))
            }

    private fun conflict(op: SyncOp, item: ItemRow, wanted: String) = obj(
        "item_id" to item.id,
        "phone" to obj("who" to op.actorCardholderId, "what" to wanted, "when" to iso(op.occurredAt)),
        "server" to obj("who" to item.holder, "what" to if (item.removed) "REMOVED" else item.status, "when" to item.changedAt),
    )

    /** Creates a row whose id or unique key makes a retry harmless. */
    private suspend fun itemIdWithCode(code: String): String? =
        db.list(ITEMS, where("code" to eq(code)), fields = listOf("id"), limit = 1).firstOrNull()?.str("id")

    /**
     * Two phones can register the same QR code offline: the second is a CONFLICT for an admin, not
     * "already done". A reused INV label can only be a bug, so it stays REJECTED.
     */
    private fun codeTaken(code: String, existingId: String?, isLabel: Boolean): Applied {
        if (isLabel) throw Invalid("Label already used")
        return Applied(
            OpResult.CONFLICT,
            conflict = obj("code" to code, "existing_item_id" to existingId),
            reason = "QR code already used by another item",
        )
    }

    /** Creates the item; null when it now exists as ours, or the [codeTaken] result if another phone won the race. */
    private suspend fun createItemOnce(code: String, id: String, isLabel: Boolean, body: JSONObject): Applied? {
        try {
            db.create(ITEMS, body)
        } catch (e: DuplicateKey) {
            val owner = itemIdWithCode(code)
            if (owner != null && owner != id) return codeTaken(code, owner, isLabel)
        }
        return null
    }

    private suspend fun createOnce(collection: String, body: JSONObject) {
        try {
            db.create(collection, body)
        } catch (e: DuplicateKey) {
            // Already written by an earlier attempt.
        }
    }

    /** Audit rows keyed "<op_id>:<n>" so a retried op never duplicates them. */
    private inner class Audit(private val op: SyncOp) {
        private var n = 0
        suspend fun write(sessionId: String?, event: String, details: JSONObject) {
            createOnce(AUDIT, obj(
                "session_id" to sessionId, "actor_cardholder_id" to op.actorCardholderId, "event_type" to event,
                "details" to details.put("opId", op.opId), "created_at" to now(), "op_key" to "${op.opId}:${n++}",
            ))
        }
    }

    private fun now() = clock.instant().toString()

    private class Invalid(message: String) : RuntimeException(message)

    private fun JSONObject.need(key: String) = str(key)?.takeIf { it.isNotEmpty() } ?: throw Invalid("Missing $key")
    private fun JSONObject.needLong(key: String) = long(key) ?: throw Invalid("Missing $key")
    private fun String.oneOf(allowed: Set<String>) = also { if (it !in allowed) throw Invalid("Bad value $it") }

    companion object {
        const val PREFIX = "INV"
        const val NOTE_MAX = 200
        val CODE = Regex("INV-[0-9]{6}")
        private val STATUSES = setOf("AVAILABLE", "HELD", "UNVERIFIED", "MISSING")
        private val HOLDING = setOf("HELD", "UNVERIFIED")
        private val CLOSED = setOf("CONFIRMED", "EXPIRED", "CANCELLED")
        private val ACTIONS = setOf("TAKE", "RETURN")
        private val REASONS = setOf("LOST", "BROKEN", "RETIRED", "OTHER")

        /** Directus time columns are DATETIME, always UTC (SERVER.md). */
        fun iso(millis: Long): String = Instant.ofEpochMilli(millis).toString()
    }
}

/** Directus booleans come back as true/false (or 1/0 from some drivers). */
internal fun JSONObject.bool(key: String): Boolean = when (val v = opt(key)) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v == "true" || v == "1"
    else -> false
}
