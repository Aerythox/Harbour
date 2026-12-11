package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What a card tap on the idle screen does: sign in or reject. Admins come only from the database's
 * card list (user decision, 2026-12-10: no first-admin setup). Plain class so it can be tested
 * without Android's main dispatcher.
 */
class CardSignIn(
    private val cards: CardRepository,
    private val scope: CoroutineScope,
    /** Fetches the card list again; true when it was replaced. Tried once for an unknown card. */
    private val refreshCards: suspend () -> Boolean = { false },
) {
    private val _events = Channel<IdleEvent>(Channel.BUFFERED)
    val events: Flow<IdleEvent> = _events.receiveAsFlow()

    /** One tap at a time, so two quick taps can't sign in twice at once. */
    private val taps = Mutex()

    private val _checking = MutableStateFlow(false)
    /** True from a tap until it signs in or is rejected (an unknown card may wait for the list, up to 4 s). */
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    fun onCardTapped(uid: CardUid) {
        scope.launch {
            taps.withLock {
                _checking.value = true
                try {
                    _events.send(eventFor(uid))
                } finally {
                    _checking.value = false
                }
            }
        }
    }

    private suspend fun eventFor(uid: CardUid, mayRefresh: Boolean = true): IdleEvent = when (val result = cards.lookup(uid)) {
        is CardLookup.Registered -> IdleEvent.SignedIn(result.user)
        is CardLookup.Inactive -> IdleEvent.Rejected(IdleEvent.Reason.Inactive, uid)
        is CardLookup.Paused -> IdleEvent.Rejected(IdleEvent.Reason.Paused, uid)
        // Maybe added since the last download: fetch the list once and look again.
        CardLookup.Unknown ->
            if (mayRefresh && refreshCards()) eventFor(uid, mayRefresh = false)
            else IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, uid)
    }
}
