package com.vertex.harbour.core.db

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import org.json.JSONObject

// Conversions between the app's models and the database's TEXT values.

val ItemStatus.dbValue: String
    get() = when (this) {
        ItemStatus.Available -> "AVAILABLE"
        ItemStatus.Held -> "HELD"
        ItemStatus.Unverified -> "UNVERIFIED"
        ItemStatus.Missing -> "MISSING"
    }

fun itemStatusOf(db: String): ItemStatus = when (db) {
    "AVAILABLE" -> ItemStatus.Available
    "HELD" -> ItemStatus.Held
    "UNVERIFIED" -> ItemStatus.Unverified
    "MISSING" -> ItemStatus.Missing
    else -> error("Unknown item status in database: $db")
}

val UserRole.dbValue: String
    get() = when (this) {
        UserRole.Regular -> "USER"
        UserRole.Admin -> "ADMIN"
    }

fun userRoleOf(db: String): UserRole = when (db) {
    "USER" -> UserRole.Regular
    "ADMIN" -> UserRole.Admin
    else -> error("Unknown user role in database: $db")
}

val LineAction.dbValue: String
    get() = when (this) {
        LineAction.Take -> "TAKE"
        LineAction.Return -> "RETURN"
    }

fun ItemWithHolder.toModel(): Item = Item(
    id = item.id,
    code = item.code,
    name = item.name,
    status = itemStatusOf(item.status),
    holder = item.holderUserId?.let { id ->
        User(id, holderName.orEmpty(), holderRole?.let(::userRoleOf) ?: UserRole.Regular)
    },
)

fun jsonOf(details: Map<String, Any?>): String = JSONObject(details).toString()

fun mapOfJson(json: String): Map<String, String> {
    val obj = JSONObject(json)
    return obj.keys().asSequence().associateWith { obj.get(it).toString() }
}

/** Our own item labels: INV- plus 6 digits. Store barcodes are digits only, so they cannot collide. */
object LabelCodes {
    private val PATTERN = Regex("^INV-(\\d{6})$")

    fun isLabel(code: String) = PATTERN.matches(code)

    fun numberOf(code: String): Int? = PATTERN.matchEntire(code)?.groupValues?.get(1)?.toInt()

    fun format(number: Long): String {
        require(number in 1..999_999) { "INV label numbers are exhausted ($number)" }
        return "INV-" + number.toString().padStart(6, '0')
    }
}
