package com.vertex.harbour.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * The same harbour-company.json the app is built with (user decision 2026-12-11), named by
 * HARBOUR_COMPANY_FILE. Everything company-specific comes from it: table prefix, people source,
 * card rules, name tags. It never holds a key or an address. Errors name the field, never its value.
 */
class Company(
    val tablePrefix: String,
    val holders: Holders,
    val cards: Cards,
    val cardRules: List<CardRule>,
    val nameTags: List<String>,
) {
    data class Holders(
        val collection: String, val id: String, val firstName: String, val lastName: String,
        val status: String, val activeValue: String, val deletedAt: String?,
    )

    data class Cards(
        val collection: String, val id: String, val holderId: String, val number: String,
        val status: String, val activeValue: String, val validFrom: String?, val validUntil: String?, val deletedAt: String?,
    )

    val tables: Tables get() = Tables(tablePrefix)

    /** Harbour's own collections: the prefix + a fixed name. */
    class Tables(prefix: String) {
        val items = prefix + "items"
        val sessions = prefix + "sessions"
        val sessionItems = prefix + "session_items"
        val audit = prefix + "audit_log"
        val labelCounter = prefix + "label_counter"
        val people = prefix + "people"
        val devices = prefix + "devices"
    }

    companion object {
        private val IDENT = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun load(file: File): Company {
            require(file.isFile) { "harbour-company.json: the file named by HARBOUR_COMPANY_FILE does not exist" }
            return parse(file.readText())
        }

        fun parse(text: String): Company {
            val root = try { Json.parseToJsonElement(text) as JsonObject } catch (e: Exception) { bad("the file is not a valid JSON object") }
            if ((root["schemaVersion"] as? JsonPrimitive)?.intOrNull != 1) bad("schemaVersion must be 1")
            val people = root.obj("people")
            val h = people.obj("holders")
            val c = people.obj("cards")
            val rules = root.list("cardRules").map { name -> CardRule.entries.firstOrNull { it.name == name } ?: bad("cardRules has an unknown rule") }
            if (rules.isEmpty() || rules.distinct().size != rules.size) bad("cardRules must list at least one rule, each once")
            return Company(
                tablePrefix = root.ident("tablePrefix"),
                holders = Holders(
                    h.ident("collection"), h.ident("id"), h.ident("firstName"), h.ident("lastName"),
                    h.ident("status"), h.text("activeValue"), h.optionalIdent("deletedAt"),
                ),
                cards = Cards(
                    c.ident("collection"), c.ident("id"), c.ident("holderId"), c.ident("number"),
                    c.ident("status"), c.text("activeValue"),
                    c.optionalIdent("validFrom"), c.optionalIdent("validUntil"), c.optionalIdent("deletedAt"),
                ),
                cardRules = rules,
                nameTags = root.list("nameTags").map { it.trim() }.filter { it.isNotEmpty() },
            )
        }

        private fun bad(why: String): Nothing = throw IllegalArgumentException("harbour-company.json: $why")
        private fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: bad("$key is missing")
        private fun JsonObject.list(key: String): List<String> =
            (this[key] as? JsonArray ?: bad("$key must be a list")).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: bad("$key must hold text only") }
        private fun JsonObject.text(key: String): String =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: bad("$key is missing")
        private fun JsonObject.ident(key: String) = text(key).also { if (!IDENT.matches(it)) bad("$key must be a plain table or column name") }
        private fun JsonObject.optionalIdent(key: String): String? =
            if (this[key] == null || this[key] is JsonNull) null else ident(key)
    }
}

/** How a tapped UID becomes the number the access system stores (same rules as the app). */
enum class CardRule { WIEGAND26_LE, UID32_LE, UID32_BE }

/** Every number a tap may be stored as, one per rule in order, duplicates dropped. */
fun cardNumberCandidates(uidHex: String, rules: List<CardRule>): List<String> {
    val hex = uidHex.trim().removePrefix("0x").replace(":", "").replace(" ", "")
    if (hex.length < 6 || hex.length % 2 != 0 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return emptyList()
    val bytes = hex.chunked(2).map { it.toInt(16) }
    return rules.mapNotNull { rule ->
        when (rule) {
            CardRule.WIEGAND26_LE -> (bytes[2] * 100_000L + bytes[1] * 256 + bytes[0]).toString()
            CardRule.UID32_LE -> hex.takeIf { it.length == 8 }?.chunked(2)?.reversed()?.joinToString("")?.toLong(16)?.toString()
            CardRule.UID32_BE -> hex.takeIf { it.length == 8 }?.toLong(16)?.toString()
        }
    }.distinct()
}
