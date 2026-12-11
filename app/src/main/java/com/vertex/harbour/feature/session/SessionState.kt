package com.vertex.harbour.feature.session

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.feature.idle.SyncFooter

const val SESSION_SECONDS = 180

enum class SessionPhase {
    /** Writing the OPEN session row. Nothing can be scanned yet. */
    Opening,
    Scanning,
    Reviewing,
    Confirmed,
    Expired,
    /** The cancel was saved; the screen goes back to idle. */
    Cancelled,
    /** The session row could not be written. Nothing was saved. */
    OpenFailed,
}

/** How a notice looks and feels. Taking/Returning/Warning mean the item was added; Error means it was not. */
enum class NoticeKind { Taking, Returning, Warning, Error, Info }

/**
 * Feedback for the last scan or tap. [id] is new for every notice, so the screen can play
 * haptics and sound once per notice. A [sticky] notice stays until something replaces it.
 */
data class Notice(
    val kind: NoticeKind,
    val text: String,
    val id: Long,
    val sticky: Boolean = false,
)

/** Units of one product (same store barcode) that aren't on the list yet. */
data class UnitPicker(val barcode: String, val units: List<Item>)

data class SessionState(
    val user: User,
    val phase: SessionPhase = SessionPhase.Opening,
    val lines: List<SessionLine> = emptyList(),
    val secondsLeft: Int = SESSION_SECONDS,
    val notice: Notice? = null,
    /** Someone else tapped their card and we are waiting for the answer. */
    val takeoverBy: User? = null,
    /** Items that changed after they were scanned, found when confirming. */
    val conflictItemIds: List<String> = emptyList(),
    /** Several units share a scanned store barcode: which one? */
    val picker: UnitPicker? = null,
    /** Same as Idle's footer; the session shows "Offline · N changes waiting" under the header. */
    val sync: SyncFooter = SyncFooter.Synced(lastSyncAt = null),
) {
    val taking get() = lines.filter { it.action == LineAction.Take }
    val returning get() = lines.filter { it.action == LineAction.Return }
}
