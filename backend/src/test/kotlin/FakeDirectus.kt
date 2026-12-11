package com.vertex.harbour

import com.vertex.harbour.directus.DirectusApi
import com.vertex.harbour.directus.DirectusUnreachable
import com.vertex.harbour.directus.JsonRow
import com.vertex.harbour.directus.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** In-memory Directus with the filter operators Harbour uses. Every write is recorded in order. */
class FakeDirectus : DirectusApi {
    val tables = mutableMapOf<String, MutableList<JsonObject>>()
    val writes = mutableListOf<String>()
    var unreachable = false
    private var auditId = 0L

    fun rows(collection: String) = tables.getOrPut(collection) { mutableListOf() }

    override suspend fun list(collection: String, filter: JsonObject?, fields: List<String>, sort: String?, limit: Int): List<JsonObject> {
        if (unreachable) throw DirectusUnreachable(IOException("offline"))
        var result = rows(collection).filter { filter == null || matches(it, filter) }
        if (sort != null) result = result.sortedBy { it.str(sort) ?: "" }
        if (limit >= 0) result = result.take(limit)
        return result
    }

    override suspend fun create(collection: String, body: JsonObject): JsonObject {
        if (unreachable) throw DirectusUnreachable(IOException("offline"))
        val row = if (collection == "acme_harbour_audit_log") JsonObject(body + ("id" to JsonPrimitive(++auditId))) else body
        rows(collection) += row
        writes += "create $collection ${body.str("event_type") ?: ""}".trim()
        return row
    }

    override suspend fun update(collection: String, id: String, body: JsonObject): JsonObject {
        if (unreachable) throw DirectusUnreachable(IOException("offline"))
        val key = if (collection == "acme_harbour_label_counter") "prefix" else "id"
        val list = rows(collection)
        val index = list.indexOfFirst { it.str(key) == id }
        check(index >= 0) { "No $collection row $id" }
        list[index] = JsonObject(list[index] + body)
        writes += "update $collection"
        return list[index]
    }

    override suspend fun delete(collection: String, id: String) {
        rows(collection).removeIf { it.str("id") == id }
        writes += "delete $collection"
    }

    private fun matches(row: JsonObject, filter: JsonObject): Boolean = filter.all { (key, condition) ->
        when (key) {
            "_or" -> condition.jsonArray.any { matches(row, it.jsonObject) }
            "_and" -> condition.jsonArray.all { matches(row, it.jsonObject) }
            else -> condition.jsonObject.all { (op, value) -> test(row[key], op, value) }
        }
    }

    private fun test(actual: JsonElement?, op: String, value: JsonElement): Boolean {
        val a = (actual as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        return when (op) {
            "_eq" -> a == value.jsonPrimitive.content
            "_null" -> (a == null) == value.jsonPrimitive.content.toBoolean()
            "_in" -> a != null && (value as JsonArray).any { it.jsonPrimitive.content == a }
            "_lt" -> a != null && compare(a, value.jsonPrimitive.content) < 0
            "_gte" -> a != null && compare(a, value.jsonPrimitive.content) >= 0
            else -> error("Unsupported filter $op")
        }
    }

    private fun compare(a: String, b: String): Int =
        runCatching { Instant.parse(a).compareTo(Instant.parse(b)) }.getOrElse { a.compareTo(b) }
}

class MutableClock(var now: Instant = Instant.parse("2026-12-07T09:00:00Z")) : Clock() {
    override fun instant(): Instant = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}

/** Made-up people only: never names from the real access tables. */
fun FakeDirectus.seed() {
    rows("acme_cardholders") += listOf(
        row("id" to HOLDER_ALEX, "first_name" to "alex", "last_name" to "parker", "status" to "Active", "deleted_at" to null),
        row("id" to HOLDER_SAM, "first_name" to "Trainee", "last_name" to "Sam Rivera", "status" to "Active", "deleted_at" to null),
        row("id" to HOLDER_GONE, "first_name" to "Jordan", "last_name" to "Lee", "status" to "Inactive", "deleted_at" to null),
    )
    rows("acme_cards") += listOf(
        // 0x04A1B2C3 = 77705923 (big-endian)
        row("id" to "c1", "cardholder_id" to HOLDER_ALEX, "card_number" to "77705923", "print_number" to null,
            "status" to "Active", "valid_from" to "2026-01-01", "valid_until" to "2027-01-01", "deleted_at" to null),
        row("id" to "c2", "cardholder_id" to HOLDER_SAM, "card_number" to "1001", "print_number" to null,
            "status" to "Active", "valid_from" to null, "valid_until" to null, "deleted_at" to null),
        row("id" to "c3", "cardholder_id" to HOLDER_GONE, "card_number" to "1002", "print_number" to null,
            "status" to "Active", "valid_from" to null, "valid_until" to null, "deleted_at" to null),
        row("id" to "c4", "cardholder_id" to HOLDER_SAM, "card_number" to "1003", "print_number" to null,
            "status" to "Active", "valid_from" to "2026-01-01", "valid_until" to "2026-06-30", "deleted_at" to null),
    )
    rows("acme_harbour_people") += row("cardholder_id" to HOLDER_ALEX, "role" to "ADMIN", "status" to "ACTIVE", "display_name" to null)
    rows("acme_harbour_label_counter") += row("prefix" to "INV", "last_value" to 2)
    rows("acme_harbour_devices") += row("id" to DEVICE, "name" to "Test phone")
    rows("acme_harbour_items") += listOf(
        item("i1", "INV-000001", "Cordless drill", "AVAILABLE", null, "4800000000017"),
        item("i2", "INV-000002", "Cordless drill", "AVAILABLE", null, "4800000000017"),
    )
}

fun item(id: String, code: String, name: String, status: String, holder: String?, barcode: String?) = row(
    "id" to id, "code" to code, "name" to name, "status" to status, "holder_cardholder_id" to holder,
    "product_barcode" to barcode, "created_at" to "2026-12-01T00:00:0${id.last()}Z",
)

fun row(vararg pairs: Pair<String, Any?>): JsonRow = com.vertex.harbour.directus.obj(*pairs)

const val HOLDER_ALEX = "00000000-0000-0000-0000-00000000000a"
const val HOLDER_SAM = "00000000-0000-0000-0000-00000000000b"
const val HOLDER_GONE = "00000000-0000-0000-0000-00000000000c"
const val DEVICE = "11111111-1111-1111-1111-111111111111"
const val ALEX_UID = "04A1B2C3"
const val SAM_UID = "000003E9" // 1001 (UID32_BE)

/** The committed example (made-up company), so the tests also prove it parses. */
val EXAMPLE_COMPANY_FILE: String = java.io.File("../harbour-company.example.json").absolutePath
val TestCompany: com.vertex.harbour.domain.Company by lazy { com.vertex.harbour.domain.Company.load(java.io.File(EXAMPLE_COMPANY_FILE)) }
