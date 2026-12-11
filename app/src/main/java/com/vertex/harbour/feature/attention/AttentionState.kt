package com.vertex.harbour.feature.attention

/**
 * Admin "Needs attention": expired sessions and sync conflicts, one tap to resolve each
 * (SERVER.md "Phone admin"). Online it lists the server's view; offline only this phone's
 * own expired sessions ([online] false), and conflicts can't be shown.
 */
data class AttentionState(
    val loading: Boolean = true,
    val online: Boolean = true,
    val entries: List<AttentionEntry> = emptyList(),
    /** The entry being resolved right now: disable its buttons. */
    val busyId: String? = null,
    val error: String? = null,
)

sealed interface AttentionEntry {
    val id: String

    /** A session that ran out with items still marked unverified under [holderName]. */
    data class ExpiredSession(
        override val id: String,
        /** Short name ("Mark G."). */
        val holderName: String,
        val expiredAt: Long,
        /** "Label printer (INV-000004)" for each item it left unverified. */
        val items: List<String>,
    ) : AttentionEntry

    /** The phone and the server disagreed about one item; the server kept its version for now. */
    data class Conflict(
        override val id: String,
        val itemName: String,
        val itemCode: String,
        val phone: Side,
        val server: Side,
    ) : AttentionEntry

    /** [who] is a short name or "Card holder"; [what] is the status, e.g. "Held", "Available". */
    data class Side(val who: String, val what: String, val at: Long)
}

/** How an expired session is closed: they did take everything / nothing left the room / items are gone. */
enum class SessionResolution { CONFIRMED, RESTORED, MISSING }

/** KEEP_SERVER leaves the item as the server has it; APPLY_PHONE applies the phone's change. */
enum class ConflictChoice { KEEP_SERVER, APPLY_PHONE }

/** What AttentionScreen calls. */
interface AttentionActions {
    fun resolveSession(sessionId: String, resolution: SessionResolution)
    fun resolveConflict(opId: String, choice: ConflictChoice)
    fun retry()
    fun back()
}
