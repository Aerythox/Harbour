package com.vertex.harbour.feature.idle

import com.vertex.harbour.core.data.AdminSetup
import com.vertex.harbour.core.data.CardLookup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.FirstAdminResult
import com.vertex.harbour.core.nfc.CardUid
import kotlinx.coroutines.CancellationException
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

enum class FirstAdminStep { Confirm, Name }

/** First-run setup for one unregistered card (user decision, 2026-12-07; Sue's spec). */
data class FirstAdminSetup(
    val uid: CardUid,
    val step: FirstAdminStep = FirstAdminStep.Confirm,
    val name: String = "",
    val busy: Boolean = false,
    val error: String? = null,
)

data class SignInState(
    /** No admin exists yet: idle shows the "New install" hint. */
    val needsFirstAdmin: Boolean = false,
    /** Non-null while an unregistered card is being offered the admin role. */
    val setup: FirstAdminSetup? = null,
)

/**
 * What a card tap on the idle screen does: sign in, reject, or (while no admin exists) offer the
 * tapped card the admin role. Plain class so it can be tested without Android's main dispatcher.
 */
class CardSignIn(
    private val cards: CardRepository,
    private val adminSetup: AdminSetup,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(SignInState())
    val state: StateFlow<SignInState> = _state.asStateFlow()

    private val _events = Channel<IdleEvent>(Channel.BUFFERED)
    val events: Flow<IdleEvent> = _events.receiveAsFlow()

    /** One tap at a time, so two quick taps can't both open setup or sign in twice. */
    private val taps = Mutex()

    /** Re-reads whether an admin exists. Call whenever the idle screen is shown. */
    fun refresh() {
        scope.launch {
            val needs = orFalse { adminSetup.needsFirstAdmin() }
            _state.value = _state.value.copy(needsFirstAdmin = needs)
        }
    }

    fun onCardTapped(uid: CardUid) {
        val setup = _state.value.setup
        if (setup != null && (setup.uid == uid || setup.busy)) return // same card again, or saving
        scope.launch {
            taps.withLock {
                // A different card during setup starts over with that card, like the admin hand-off.
                _state.value = _state.value.copy(setup = null)
                handle(uid)
            }
        }
    }

    private suspend fun handle(uid: CardUid) {
        val event = when (val result = cards.lookup(uid)) {
            is CardLookup.Registered -> IdleEvent.SignedIn(result.user)
            is CardLookup.Inactive -> IdleEvent.Rejected(IdleEvent.Reason.Inactive, uid)
            CardLookup.Unknown -> {
                val needs = orFalse { adminSetup.needsFirstAdmin() }
                _state.value = _state.value.copy(
                    needsFirstAdmin = needs,
                    setup = if (needs) FirstAdminSetup(uid) else null,
                )
                if (needs) return
                IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, uid)
            }
        }
        _events.send(event)
    }

    /** Step 1 "Make me admin": go on to the name. */
    fun confirmAdmin() = updateSetup(FirstAdminStep.Confirm) { it.copy(step = FirstAdminStep.Name, error = null) }

    /** Step 2 "Back": return to the confirmation, keeping the typed name. */
    fun backToConfirm() = updateSetup(FirstAdminStep.Name) { it.copy(step = FirstAdminStep.Confirm, error = null) }

    fun onNameChange(name: String) = updateSetup(FirstAdminStep.Name) { it.copy(name = name, error = null) }

    /** "Cancel", system back on step 1, or the idle timeout. Nothing is saved. */
    fun cancelSetup() {
        if (_state.value.setup?.busy == true) return
        _state.value = _state.value.copy(setup = null)
    }

    /** Step 2 "Finish setup". */
    fun finishSetup() {
        val setup = _state.value.setup ?: return
        if (setup.step != FirstAdminStep.Name || setup.busy) return
        if (setup.name.isBlank()) {
            _state.value = _state.value.copy(setup = setup.copy(error = NAME_ERROR))
            return
        }
        _state.value = _state.value.copy(setup = setup.copy(busy = true, error = null))
        scope.launch {
            val result = try {
                adminSetup.createFirstAdmin(setup.uid, setup.name)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    setup = _state.value.setup?.copy(busy = false, error = SAVE_ERROR),
                )
                return@launch
            }
            when (result) {
                is FirstAdminResult.Created -> {
                    _state.value = SignInState(needsFirstAdmin = false)
                    _events.send(IdleEvent.SignedIn(result.admin, firstAdmin = true))
                }
                FirstAdminResult.AdminAlreadyExists -> {
                    _state.value = SignInState(needsFirstAdmin = false)
                    _events.send(IdleEvent.Rejected(IdleEvent.Reason.NotRegistered, setup.uid))
                }
                FirstAdminResult.CardAlreadyRegistered -> {
                    _state.value = _state.value.copy(setup = null)
                    taps.withLock { handle(setup.uid) } // signs in normally
                }
                FirstAdminResult.InvalidName -> _state.value = _state.value.copy(
                    setup = _state.value.setup?.copy(busy = false, error = NAME_ERROR),
                )
            }
        }
    }

    private fun updateSetup(onStep: FirstAdminStep, change: (FirstAdminSetup) -> FirstAdminSetup) {
        val setup = _state.value.setup ?: return
        if (setup.step != onStep || setup.busy) return
        _state.value = _state.value.copy(setup = change(setup))
    }

    /** A failed check never offers admin: the card is then just "not registered". */
    private suspend fun orFalse(check: suspend () -> Boolean): Boolean = try {
        check()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    companion object {
        const val NAME_ERROR = "Type your name."
        const val SAVE_ERROR = "Couldn't finish setup. Nothing was saved. Try again."
    }
}
