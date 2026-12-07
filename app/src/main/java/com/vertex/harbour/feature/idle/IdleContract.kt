package com.vertex.harbour.feature.idle

import com.vertex.harbour.BuildConfig
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.nfc.NfcState

data class IdleUiState(
    val nfc: NfcState = NfcState.Unknown,
    val showDebugTools: Boolean = BuildConfig.DEBUG,
)

sealed interface IdleEvent {
    /** [firstAdmin]: this card was just made the first admin (Admin choice shows a welcome). */
    data class SignedIn(val user: User, val firstAdmin: Boolean = false) : IdleEvent
    data class Rejected(val reason: Reason, val uid: CardUid) : IdleEvent

    enum class Reason { NotRegistered, Inactive }
}