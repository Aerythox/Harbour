package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.sync.SyncFailure
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-memory Directus with the filter operators and unique keys Harbour relies on (SERVER.md
 * "Phone-direct mode"). [currentUser] stands in for $CURRENT_USER. Made-up data only.
 */
class FakeDirectus(var currentUser: String = "phone-user-1") : DirectusApi {
    val tables = mutableMapOf<String, MutableList<JSONObject>>()
    var offline = false
    /** Fail the next create in this collection with a network error (simulates a crash mid-op). */
    var failNextCreateIn: String? = null
    var creates = 0

    fun rows(collection: String) = tables.getOrPut(collection) { mutableListOf() }

    override suspend fun list(collection: String, filter: JSONObject?, fields: List<String>, sort: String?, limit: Int): List<JSONObject> {
        if (offline) throw SyncFailure.Network()
        var result = rows(collection).filter { filter == null || matches(it, filter) }
        if (sort != null) {
            val key = sort.removePrefix("-")
            result = result.sortedWith(compareBy<JSONObject> { it.str(key)?.toLongOrNull() ?: Long.MIN_VALUE }.thenBy { it.str(key) })
            if (sort.startsWith("-")) result = result.reversed()
        }
        if (limit >= 0) result = result.take(limit)
        return result.map { JSONObject(it.toString()) }
    }

    override suspend fun create(collection: String, body: JSONObject): JSONObject {
        if (offline) throw SyncFailure.Network()
        if (failNextCreateIn == collection) { failNextCreateIn = null; throw SyncFailure.Network() }
        val keys = (UNIQUE[collection] ?: emptyList()) + primaryKey(collection)
        for (key in keys) {
            val value = body.str(key) ?: continue
            if (rows(collection).any { it.str(key) == value }) throw DuplicateKey(collection)
        }
        val row = JSONObject(body.toString())
        if (collection == "acme_harbour_audit_log") row.put("id", rows(collection).size + 1)
        rows(collection) += row
        creates++
        return row
    }

    override suspend fun update(collection: String, id: String, body: JSONObject): JSONObject {
        if (offline) throw SyncFailure.Network()
        val row = rows(collection).firstOrNull { it.str(primaryKey(collection)) == id } ?: throw SyncFailure.Unauthorized(403)
        body.keys().forEach { row.put(it, body.get(it)) }
        return row
    }

    private fun primaryKey(collection: String) = when (collection) {
        "acme_harbour_people" -> "cardholder_id"
        "acme_harbour_sync_ops" -> "op_id"
        "acme_harbour_label_counter" -> "prefix"
        "acme_harbour_label_blocks" -> "block_key"
        else -> "id"
    }

    private fun matches(row: JSONObject, filter: JSONObject): Boolean = filter.keys().asSequence().all { key ->
        val condition = filter.getJSONObject(key)
        condition.keys().asSequence().all { op -> test(row.str(key), op, condition.get(op)) }
    }

    private fun test(actual: String?, op: String, value: Any): Boolean {
        val expected = value.toString().replace("\$CURRENT_USER", currentUser)
        return when (op) {
            "_eq" -> if (value == JSONObject.NULL) actual == null else actual == expected
            "_null" -> (actual == null) == (value == true)
            "_in" -> actual != null && (value as JSONArray).let { arr -> (0 until arr.length()).any { arr.get(it).toString() == actual } }
            "_lte" -> actual != null && actual.toLong() <= expected.toLong()
            "_gte" -> actual != null && actual.toLong() >= expected.toLong()
            else -> error("Unsupported filter $op")
        }
    }

    companion object {
        val UNIQUE = mapOf(
            "acme_harbour_items" to listOf("code"),
            "acme_harbour_sync_ops" to listOf("device_seq"),
            "acme_harbour_session_items" to listOf("line_key"),
            "acme_harbour_audit_log" to listOf("op_key"),
        )
    }
}

fun row(vararg pairs: Pair<String, Any?>): JSONObject = obj(*pairs)
