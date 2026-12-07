package com.vertex.harbour.feature.idle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vertex.harbour.HarbourApp
import com.vertex.harbour.core.data.AdminSetup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class IdleViewModel(
    private val reader: CardReader,
    cards: CardRepository,
    adminSetup: AdminSetup,
) : ViewModel() {

    val state: StateFlow<IdleUiState> = reader.state
        .map { IdleUiState(nfc = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IdleUiState())

    /** Sign-in and first-admin setup. */
    val signIn = CardSignIn(cards, adminSetup, viewModelScope)

    /** The screen collects this only while it is visible, so taps on other screens are ignored here. */
    val taps: Flow<CardUid> = reader.taps

    val events: Flow<IdleEvent> = signIn.events

    fun onCardTapped(uid: CardUid) = signIn.onCardTapped(uid)

    private var simulatedTaps = 0

    /**
     * Debug only: cycles Test User, DEBUG0002, unknown card. DEBUG0002 is unregistered on a fresh
     * install, so it is offered the admin role, and is the admin card once setup is done.
     */
    fun onSimulateTap() {
        onCardTapped(CardUid(DEBUG_UIDS[simulatedTaps++ % DEBUG_UIDS.size]))
    }

    companion object {
        private val DEBUG_UIDS = listOf("DEBUG0001", "DEBUG0002", "DEBUG9999")

        val Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HarbourApp
                IdleViewModel(app.container.cardReader, app.container.cardRepository, app.container.adminSetup)
            }
        }
    }
}
