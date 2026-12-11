package com.vertex.harbour.core.model

enum class UserRole { Regular, Admin }

/**
 * [name] is the full name as stored. Screens never show it: they use [displayName] ("Mark G.") and
 * [greetingName] ("Mark"). Once the phone talks to the server these come from it (the server also
 * strips the company's name tags); until then they're computed locally with the same rule.
 */
data class User(
    val id: String,
    val name: String,
    val role: UserRole,
    val displayName: String = PersonNames.displayName(name),
    val greetingName: String = PersonNames.greetingName(name),
)

/** The phone's copy of the server's NameRules (without the tag list, which is server config). */
object PersonNames {
    const val FALLBACK = "Card holder"

    fun displayName(fullName: String?): String {
        val words = words(fullName)
        return when (words.size) {
            0 -> FALLBACK
            1 -> words[0]
            else -> "${words.first()} ${words.last().first().uppercaseChar()}."
        }
    }

    fun greetingName(fullName: String?): String = words(fullName).firstOrNull() ?: FALLBACK

    private fun words(fullName: String?): List<String> =
        fullName.orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }.map(::titleCase)

    private fun titleCase(word: String) =
        word.lowercase().split('-').joinToString("-") { part -> part.replaceFirstChar { it.titlecaseChar() } }
}

/** "Held by you" for the person looking at it, otherwise "Held by Mark G.". */
fun heldByText(holder: User, viewer: User): String =
    if (holder.id == viewer.id) "Held by you" else "Held by ${holder.displayName}"
