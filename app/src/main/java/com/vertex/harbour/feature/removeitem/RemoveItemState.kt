package com.vertex.harbour.feature.removeitem

/**
 * Admin "Remove an item" (also restores). Soft delete only: the item row stays, its code is never
 * reused, and exports still list it (Moe, SERVER.md "Phone-direct mode"). Items are picked from a list (no camera). Removing is refused while
 * the item is HELD, UNVERIFIED or in an OPEN session, so [Blocked] has no "remove anyway".
 */
sealed interface RemoveItemState {
    /**
     * Every item, like People (user, 2026-12-11: no camera here). [items] are the kept ones and
     * [removedItems] the removed ones (for restore), both by name and already filtered by [query]
     * (name or code, ignoring case).
     */
    data class ItemList(
        val query: String = "",
        val loading: Boolean = true,
        val items: List<RemoveListItem> = emptyList(),
        val removedItems: List<RemoveListItem> = emptyList(),
        val error: String? = null,
    ) : RemoveItemState

    /** Remove is enabled once [reason] is picked, and for OTHER once [note] is not blank. */
    data class Confirm(
        val code: String,
        val name: String,
        val status: String,
        val reason: RemoveReason? = null,
        val note: String = "",
        val busy: Boolean = false,
        val error: String? = null,
    ) : RemoveItemState {
        val canRemove: Boolean
            get() = !busy && reason != null && (reason != RemoveReason.OTHER || note.isNotBlank())
    }

    data class Blocked(val code: String, val name: String, val why: BlockReason) : RemoveItemState

    /** Goes back to [ItemList] by itself after [AUTO_RESET_MS]. */
    data class Removed(val code: String) : RemoveItemState

    data class AlreadyRemoved(
        val code: String,
        val name: String,
        val removedAt: Long,
        val reason: RemoveReason,
        val note: String?,
        val busy: Boolean = false,
        val error: String? = null,
    ) : RemoveItemState

    /** Goes back to [ItemList] by itself after [AUTO_RESET_MS]. */
    data class Restored(val code: String) : RemoveItemState

    data class NotFound(val code: String) : RemoveItemState

    companion object {
        const val AUTO_RESET_MS = 3_000L
        const val NOTE_MAX = 200
    }
}

/** One list row. [statusText]: "Available", "Held by Sam R.", "Being returned", "Missing" or "Removed". */
data class RemoveListItem(val code: String, val name: String, val statusText: String, val removed: Boolean)

enum class RemoveReason { LOST, BROKEN, RETIRED, OTHER }

sealed interface BlockReason {
    data class HeldBy(val displayName: String) : BlockReason
    /** UNVERIFIED: a return is waiting to be confirmed or resolved. */
    data object BeingReturned : BlockReason
    data object InOpenSession : BlockReason
}

/** "Cancel" on Confirm, Blocked and AlreadyRemoved calls [scanAnother] (back to the list); [back] leaves the screen. */
interface RemoveItemActions {
    /** Filters the list by name or code. */
    fun queryChange(text: String)
    /** A list row was tapped: opens Confirm, Blocked or AlreadyRemoved for it. */
    fun pick(code: String)
    fun pickReason(reason: RemoveReason)
    /** Cut to [RemoveItemState.NOTE_MAX] characters. */
    fun noteChange(text: String)
    fun remove()
    fun restore()
    fun scanAnother()
    fun back()
}
