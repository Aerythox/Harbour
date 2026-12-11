package com.vertex.harbour.domain

import com.vertex.harbour.directus.DirectusApi
import com.vertex.harbour.directus.JsonRow
import com.vertex.harbour.directus.isIn
import com.vertex.harbour.directus.str
import com.vertex.harbour.directus.where
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

enum class Role { USER, ADMIN }

/** What the phone may know about a person: short names only (public screen, Sue's rule). */
data class Person(val id: String, val displayName: String, val greetingName: String, val role: Role)

/**
 * Builds the public names (SERVER.md "Names on screen"). [tags] are the company file's nameTags.
 */
class NameRules(tags: Collection<String>) {
    private val tags = tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    fun words(first: String?, last: String?): List<String> {
        val words = listOfNotNull(first, last).joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        while (words.isNotEmpty() && words.first().lowercase() in tags) words.removeAt(0)
        while (words.isNotEmpty() && words.last().lowercase() in tags) words.removeAt(words.lastIndex)
        return words.map(::titleCase)
    }

    fun displayName(words: List<String>): String = when (words.size) {
        0 -> FALLBACK
        1 -> words[0]
        else -> "${words.first()} ${words.last().first().uppercaseChar()}."
    }

    fun greetingName(words: List<String>): String = words.firstOrNull() ?: FALLBACK

    /** An admin-set display name (Harbour people display_name) wins over the computed one. */
    fun names(first: String?, last: String?, override: String?): Pair<String, String> {
        val custom = override?.trim()?.takeIf { it.isNotEmpty() }
        if (custom != null) return custom to custom.split(Regex("\\s+")).first()
        val words = words(first, last)
        return displayName(words) to greetingName(words)
    }

    private fun titleCase(word: String) =
        word.lowercase().split('-').joinToString("-") { part -> part.replaceFirstChar { it.titlecaseChar() } }

    companion object {
        const val FALLBACK = "Card holder"
    }
}

/**
 * The phone reads a card UID as hex; the access system stores decimal numbers. The exact mapping is
 * NOT confirmed yet (needs one test tap): until then both byte orders are tried. Change only here.
 */
sealed interface CardCheck {
    data class Valid(val person: Person) : CardCheck
    /** No card matches, or the card or its cardholder isn't active in the access system. */
    data object NotActive : CardCheck
    /** Valid card, but Harbour access is paused (Harbour people status = INACTIVE). */
    data object HarbourPaused : CardCheck
}

/** Read-only view of the real access tables plus Harbour's own people table. Never reads `pin`. */
class Directory(
    private val directus: DirectusApi,
    private val names: NameRules,
    private val clock: Clock,
    private val zone: ZoneId,
    private val company: Company,
) {
    private val h = company.holders
    private val c = company.cards
    private val PEOPLE = company.tables.people

    suspend fun checkCard(uidHex: String): CardCheck {
        val numbers = cardNumberCandidates(uidHex, company.cardRules)
        if (numbers.isEmpty()) return CardCheck.NotActive
        val credentials = directus.list(
            c.collection,
            where(c.number to isIn(numbers)),
            fields = listOfNotNull(c.id, c.holderId, c.status, c.validFrom, c.validUntil, c.deletedAt).distinct(),
        )
        val today = LocalDate.now(clock.withZone(zone))
        val valid = credentials.filter { it.isActive(c.status, c.activeValue, c.deletedAt) && it.validOn(today) }
        // Two different cardholders matching is a mapping problem: refuse rather than guess.
        val holderId = valid.mapNotNull { it.str(c.holderId) }.distinct().singleOrNull() ?: return CardCheck.NotActive
        val person = people(listOf(holderId))[holderId] ?: return CardCheck.NotActive
        return if (person.second == PersonStatus.INACTIVE) CardCheck.HarbourPaused else CardCheck.Valid(person.first)
    }

    /** Active cardholders with their Harbour role and status, keyed by cardholder id. */
    suspend fun people(ids: Collection<String>): Map<String, Pair<Person, PersonStatus>> {
        if (ids.isEmpty()) return emptyMap()
        val holders = directus.list(
            h.collection, where(h.id to isIn(ids.distinct())),
            fields = listOfNotNull(h.id, h.firstName, h.lastName, h.status, h.deletedAt).distinct(),
        )
        val harbour = directus.list(PEOPLE, where("cardholder_id" to isIn(ids.distinct())))
            .associateBy { it.str("cardholder_id") }
        return holders.filter { it.isActive(h.status, h.activeValue, h.deletedAt) }.associate { holder ->
            val id = holder.str(h.id)!!
            val row = harbour[id]
            val (display, greeting) = names.names(holder.str(h.firstName), holder.str(h.lastName), row?.str("display_name"))
            val role = if (row?.str("role") == Role.ADMIN.name) Role.ADMIN else Role.USER
            val status = if (row?.str("status") == PersonStatus.INACTIVE.name) PersonStatus.INACTIVE else PersonStatus.ACTIVE
            id to (Person(id, display, greeting, role) to status)
        }
    }

    /** Short names for holders shown on the stand, including inactive cardholders (past holders). */
    suspend fun displayNames(ids: Collection<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val holders = directus.list(h.collection, where(h.id to isIn(ids.distinct())), fields = listOf(h.id, h.firstName, h.lastName).distinct())
        val harbour = directus.list(PEOPLE, where("cardholder_id" to isIn(ids.distinct()))).associateBy { it.str("cardholder_id") }
        return holders.associate { row ->
            row.str(h.id)!! to names.names(row.str(h.firstName), row.str(h.lastName), harbour[row.str(h.id)]?.str("display_name")).first
        }
    }

    private fun JsonRow.isActive(status: String, activeValue: String, deletedAt: String?) =
        str(status).equals(activeValue, ignoreCase = true) && (deletedAt == null || str(deletedAt) == null)

    private fun JsonRow.validOn(today: LocalDate): Boolean {
        val from = c.validFrom?.let { str(it) }?.take(10)?.let(LocalDate::parse)
        val until = c.validUntil?.let { str(it) }?.take(10)?.let(LocalDate::parse)
        return (from == null || !today.isBefore(from)) && (until == null || !today.isAfter(until))
    }
}

enum class PersonStatus { ACTIVE, INACTIVE }
