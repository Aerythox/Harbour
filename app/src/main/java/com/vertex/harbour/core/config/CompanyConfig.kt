package com.vertex.harbour.core.config

import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything company-specific (user decision 2026-12-11): one harbour-company.json per company,
 * found through `harbour.companyFile` in local.properties and baked into the APK at build time
 * (BuildConfig.COMPANY_JSON). The repo only holds harbour-company.example.json with made-up values.
 * Never a key or a server address: those stay in the per-phone connection file.
 *
 * The build checks the file first (app/build.gradle.kts); [parse] checks the same shape again so
 * a bad value can never reach a Directus query.
 */
data class CompanyConfig(
    val name: String,
    val placeLabel: String?,
    val tablePrefix: String,
    val labelPrefix: String,
    val holders: HolderSource,
    val cards: CardSource,
    val cardRules: List<CardRule>,
    val nameTags: List<String>,
) {
    val tables: HarbourTables get() = HarbourTables(tablePrefix)

    companion object {
        const val SCHEMA_VERSION = 1

        /** Labels are INV-000000 in schema 1: the phone's rules and label leasing are built around it. */
        const val LABEL_PREFIX = "INV"

        /** Throws [IllegalArgumentException] naming the field (never its value) when the file is wrong. */
        fun parse(json: String): CompanyConfig {
            val root = try { JSONObject(json) } catch (e: Exception) { bad("the file is not valid JSON") }
            root.only("", "schemaVersion", "company", "tablePrefix", "labelPrefix", "people", "cardRules", "nameTags")
            if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) bad("schemaVersion must be $SCHEMA_VERSION")

            val company = root.obj("company")
            company.only("company", "name", "placeLabel")
            val labelPrefix = root.text("labelPrefix")
            if (labelPrefix != LABEL_PREFIX) bad("labelPrefix must be \"$LABEL_PREFIX\" for now")

            val people = root.obj("people")
            people.only("people", "holders", "cards")
            val h = people.obj("holders")
            h.only("people.holders", "collection", "id", "firstName", "lastName", "department", "status", "activeValue", "deletedAt")
            val c = people.obj("cards")
            c.only("people.cards", "collection", "id", "holderId", "number", "status", "activeValue", "validFrom", "validUntil", "deletedAt")

            val rules = root.array("cardRules").strings("cardRules").map { name ->
                CardRule.entries.firstOrNull { it.name == name } ?: bad("cardRules has an unknown rule (known: ${CardRule.entries.joinToString()})")
            }
            if (rules.isEmpty() || rules.distinct().size != rules.size) bad("cardRules must list at least one rule, each once")

            return CompanyConfig(
                name = company.text("company.name"),
                placeLabel = company.optionalText("placeLabel"),
                tablePrefix = root.ident("tablePrefix"),
                labelPrefix = labelPrefix,
                holders = HolderSource(
                    collection = h.ident("collection"), id = h.ident("id"),
                    firstName = h.ident("firstName"), lastName = h.ident("lastName"),
                    department = h.optionalIdent("department"),
                    status = h.ident("status"), activeValue = h.text("activeValue"),
                    deletedAt = h.optionalIdent("deletedAt"),
                ),
                cards = CardSource(
                    collection = c.ident("collection"), id = c.ident("id"), holderId = c.ident("holderId"),
                    number = c.ident("number"), status = c.ident("status"), activeValue = c.text("activeValue"),
                    validFrom = c.optionalIdent("validFrom"), validUntil = c.optionalIdent("validUntil"),
                    deletedAt = c.optionalIdent("deletedAt"),
                ),
                cardRules = rules,
                nameTags = root.array("nameTags").strings("nameTags").map { it.trim() }.filter { it.isNotEmpty() },
            )
        }

        private val IDENT = Regex("[A-Za-z_][A-Za-z0-9_]*")

        private fun bad(why: String): Nothing = throw IllegalArgumentException("harbour-company.json: $why")

        private fun JSONObject.only(where: String, vararg allowed: String) {
            val extra = keys().asSequence().filter { it !in allowed }.toList()
            if (extra.isNotEmpty()) bad("unknown field(s) ${extra.joinToString()} in ${where.ifEmpty { "the top level" }}")
        }

        private fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: bad("$key is missing")
        private fun JSONObject.array(key: String): JSONArray = optJSONArray(key) ?: bad("$key must be a list")

        private fun JSONObject.text(key: String): String {
            val field = key.substringAfterLast('.')
            val v = if (isNull(field)) null else opt(field) as? String
            return v?.trim()?.takeIf { it.isNotEmpty() } ?: bad("$key is missing")
        }

        private fun JSONObject.optionalText(key: String): String? =
            if (!has(key) || isNull(key)) null else (opt(key) as? String ?: bad("$key must be text or null")).trim().ifEmpty { null }

        private fun JSONObject.ident(key: String): String =
            text(key).also { if (!IDENT.matches(it)) bad("$key must be a plain table or column name") }

        private fun JSONObject.optionalIdent(key: String): String? =
            optionalText(key)?.also { if (!IDENT.matches(it)) bad("$key must be a plain column name or null") }

        private fun JSONArray.strings(key: String): List<String> =
            (0 until length()).map { i -> opt(i) as? String ?: bad("$key must hold text only") }
    }
}

/** The access system's cardholder table, as the phone reads it (only these columns). */
data class HolderSource(
    val collection: String,
    val id: String,
    val firstName: String,
    val lastName: String,
    val department: String?,
    val status: String,
    val activeValue: String,
    /** Null: the table has no soft delete. */
    val deletedAt: String?,
)

/** The access system's credentials table; [number] is the column a tapped card is matched against. */
data class CardSource(
    val collection: String,
    val id: String,
    val holderId: String,
    val number: String,
    val status: String,
    val activeValue: String,
    val validFrom: String?,
    val validUntil: String?,
    val deletedAt: String?,
)

/** How a tapped UID becomes the number the access system stores; tried in the configured order. */
enum class CardRule {
    /** Wiegand-26 from the little-endian UID: site = b2, card = b1 × 256 + b0, number = site × 100000 + card. */
    WIEGAND26_LE,

    /** A 4-byte UID as one decimal number, bytes reversed. */
    UID32_LE,

    /** A 4-byte UID as one decimal number, bytes as read. */
    UID32_BE,
}

/** Harbour's own collections: [prefix] + a fixed name. */
class HarbourTables(prefix: String) {
    val ops = prefix + "sync_ops"
    val devices = prefix + "devices"
    val labelBlocks = prefix + "label_blocks"
    val people = prefix + "people"
    val items = prefix + "items"
    val sessions = prefix + "sessions"
    val sessionItems = prefix + "session_items"
    val audit = prefix + "audit_log"
}
