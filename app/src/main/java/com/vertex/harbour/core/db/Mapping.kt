package com.vertex.harbour.core.db

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.PersonNames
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
        ItemStatus.Unavailable -> "UNAVAILABLE"
    }

fun itemStatusOf(db: String): ItemStatus = when (db) {
    "AVAILABLE" -> ItemStatus.Available
    "HELD" -> ItemStatus.Held
    "UNVERIFIED" -> ItemStatus.Unverified
    "MISSING" -> ItemStatus.Missing
    "UNAVAILABLE" -> ItemStatus.Unavailable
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
        userOf(id, holderName.orEmpty(), holderRole?.let(::userRoleOf) ?: UserRole.Regular, holderDisplayName, holderGreetingName)
    },
)

/** A [User] with its stored short names; empty ones (not filled yet) fall back to the local rule. */
fun userOf(id: String, name: String, role: UserRole, displayName: String?, greetingName: String?) = User(
    id = id,
    name = name,
    role = role,
    displayName = displayName?.takeIf { it.isNotEmpty() } ?: PersonNames.displayName(name),
    greetingName = greetingName?.takeIf { it.isNotEmpty() } ?: PersonNames.greetingName(name),
)

fun UserEntity.toModel(): User = userOf(id, name, userRoleOf(role), displayName, greetingName)

fun jsonOf(details: Map<String, Any?>): String = JSONObject(details).toString()

fun mapOfJson(json: String): Map<String, String> {
    val obj = JSONObject(json)
    return obj.keys().asSequence().associateWith { obj.get(it).toString() }
}

/**
 * An item's code taken from a QR code it already carries (user decision, 2026-12-11), instead of
 * an INV label. Matched ignoring case, like Directus's unique check. "INV-" in any case is ours.
 */
object TagCodes {
    const val MAX_LENGTH = 64

    /** Why [code] can't be an item's QR code, or null when it can. */
    fun problem(code: String): String? = when {
        code.isEmpty() -> "it's empty"
        code != code.trim() -> "it has spaces at the start or end"
        code.length > MAX_LENGTH -> "it's longer than $MAX_LENGTH characters"
        code.any { it.isISOControl() } -> "it has line breaks or hidden characters"
        code.startsWith(LabelCodes.PREFIX + "-", ignoreCase = true) -> "it starts with INV-, which is kept for Harbour labels"
        else -> null
    }
}

/** Our own item labels: INV- plus 6 digits. Store barcodes are digits only, so they cannot collide. */
object LabelCodes {
    const val PREFIX = "INV"

    private val PATTERN = Regex("^INV-(\\d{6})$")

    fun isLabel(code: String) = PATTERN.matches(code)

    fun numberOf(code: String): Int? = PATTERN.matchEntire(code)?.groupValues?.get(1)?.toInt()

    fun format(number: Long): String {
        require(number in 1..999_999) { "INV label numbers are exhausted ($number)" }
        return "INV-" + number.toString().padStart(6, '0')
    }
}
