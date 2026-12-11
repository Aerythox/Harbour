package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.nfc.NfcState

data class IdleUiState(
    val nfc: NfcState = NfcState.Unknown,
    /** FirstRun until the card list has loaded once; card taps can't work before that. */
    val cards: CardListState = CardListState.Ready,
    /** The idle footer: "Synced" / "Offline · N changes waiting". */
    val sync: SyncFooter = SyncFooter.Synced(lastSyncAt = null),
    /** A tapped card is being looked up (may fetch the card list first): show "Checking your card…". */
    val checkingCard: Boolean = false,
)

sealed interface CardListState {
    /** Fresh install: "Harbour needs to connect once to load ID cards." [connecting]: a try is running. */
    /** [problem]: the last try failed on the address ("Can't find the server address"); null while trying. */
    data class FirstRun(val connecting: Boolean, val problem: String? = null) : CardListState
    data object Ready : CardListState
}

sealed interface SyncFooter {
    data class Synced(val lastSyncAt: Long?) : SyncFooter

    /** Online but changes still queued (a sync is running or about to). */
    data class Waiting(val pending: Int) : SyncFooter

    /** "Offline · N changes waiting". Borrowing keeps working. */
    data class Offline(val pending: Int) : SyncFooter

    /** Sync stopped and an admin has to look. Borrowers see Offline wording; admins see [reason]. */
    data class NeedsAdmin(val pending: Int, val reason: String) : SyncFooter

    /** No connection saved yet: "Not connected · this phone works offline only". */
    data object NotConnected : SyncFooter

    /**
     * The phone's login was refused (401/403) or its device row is missing: someone switched this
     * phone off. Changes stay queued ([pending]); clears once the phone is connected again.
     */
    data class Revoked(val pending: Int) : SyncFooter
}

sealed interface IdleEvent {
    data class SignedIn(val user: User) : IdleEvent
    data class Rejected(val reason: Reason, val uid: CardUid) : IdleEvent

    /**
     * NotRegistered: card not in the list. Inactive: the card itself is off or expired ("Card not
     * active"). Paused: the card is fine but the person's Harbour access is switched off.
     * [IdleEvent.Rejected.uid] is never shown.
     */
    enum class Reason { NotRegistered, Inactive, Paused }
}