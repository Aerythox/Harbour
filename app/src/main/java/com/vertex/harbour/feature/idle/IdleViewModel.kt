package com.vertex.harbour.feature.idle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vertex.harbour.HarbourApp
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.sync.SyncService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

class IdleViewModel(
    private val reader: CardReader,
    cards: CardRepository,
    cardList: Flow<CardListState> = flowOf(CardListState.Ready),
    syncFooter: Flow<SyncFooter> = flowOf(SyncFooter.Synced(null)),
    private val onRetryConnect: () -> Unit = {},
    refreshCards: suspend () -> Boolean = { false },
) : ViewModel() {

    private val signIn = CardSignIn(cards, viewModelScope, refreshCards)

    val state: StateFlow<IdleUiState> = combine(reader.state, cardList, syncFooter, signIn.checking) { nfc, list, sync, checking ->
        IdleUiState(nfc = nfc, cards = list, sync = sync, checkingCard = checking)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IdleUiState())

    /** First run "Try again": sync as soon as the phone is online. */
    fun retryConnect() = onRetryConnect()

    /** The screen collects this only while it is visible, so taps on other screens are ignored here. */
    val taps: Flow<CardUid> = reader.taps

    val events: Flow<IdleEvent> = signIn.events

    fun onCardTapped(uid: CardUid) = signIn.onCardTapped(uid)

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HarbourApp
                val c = app.container
                IdleViewModel(
                    c.cardReader, c.cardRepository,
                    cardList = c.cardList,
                    syncFooter = c.syncFooter,
                    onRetryConnect = { SyncService.syncNow(app) },
                    refreshCards = c.sync::refreshCards,
                )
            }
        }
    }
}
