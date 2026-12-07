package com.vertex.harbour

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.feature.export.ExportController
import com.vertex.harbour.feature.register.RegisterController
import com.vertex.harbour.feature.session.SessionController
import com.vertex.harbour.feature.session.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface AppScreen {
    object Idle : AppScreen
    /** [welcome]: this admin was just created by first-run setup. */
    data class AdminChoice(val user: User, val welcome: Boolean = false) : AppScreen
    data class Session(val controller: SessionController) : AppScreen
    data class Register(val user: User, val controller: RegisterController) : AppScreen
    data class Export(val user: User, val controller: ExportController) : AppScreen
}

class AppViewModel(private val container: AppContainer) : ViewModel() {

    private val _screen = MutableStateFlow<AppScreen>(AppScreen.Idle)
    val screen: StateFlow<AppScreen> = _screen.asStateFlow()

    /** False until sessions left OPEN by a killed app have been expired. */
    private val ready = MutableStateFlow(false)

    /** Card taps from the reader, for screens that hand them off instead of using them. */
    val cardTaps: Flow<CardUid> = container.cardReader.taps

    private val _pendingTap = MutableStateFlow<CardUid?>(null)

    /** A tap made on a non-idle screen, waiting for the idle screen to treat it as a sign-in. */
    val pendingTap: StateFlow<CardUid?> = _pendingTap.asStateFlow()

    /** Leaves the current screen without writing anything and replays [uid] on the idle screen. */
    fun handOffTap(uid: CardUid) {
        endSession()
        _pendingTap.value = uid
    }

    fun consumePendingTap(uid: CardUid) {
        if (_pendingTap.value == uid) _pendingTap.value = null
    }

    init {
        // Runs every time the UI comes back, not only on process start: a swiped-away app can keep
        // its process, so Application.onCreate would not run again.
        viewModelScope.launch {
            try {
                container.sessionRepository.expireLeftovers(container.clock.instant())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Not fatal: SessionRepository.open() also expires leftovers before opening.
            }
            ready.value = true
        }
    }

    fun onSignedIn(user: User) {
        if (_screen.value != AppScreen.Idle) return // ignore extra taps while a flow is active
        viewModelScope.launch {
            ready.first { it } // hold the tap until startup cleanup is done
            if (_screen.value != AppScreen.Idle) return@launch
            enter(user)
        }
    }

    /** First-run setup just made [admin] the admin: open Admin choice with a welcome notice. */
    fun onFirstAdminCreated(admin: User) {
        if (_screen.value != AppScreen.Idle || admin.role != UserRole.Admin) return
        _screen.value = AppScreen.AdminChoice(admin, welcome = true)
    }

    fun startSession(user: User) {
        closeSession()
        val controller = SessionController(
            sessionId = UUID.randomUUID().toString(),
            user = user,
            reader = container.cardReader,
            cards = container.cardRepository,
            items = container.itemRepository,
            sessions = container.sessionRepository,
            scope = viewModelScope,
            onTakeover = ::takeOver,
            clock = container.clock,
            productUnits = { container.itemRegistry.productInfo(it).units },
        )
        _screen.value = AppScreen.Session(controller)
    }

    fun openRegister(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.Register(admin, RegisterController(admin, container.itemRegistry, viewModelScope))
    }

    fun openExport(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.Export(admin, ExportController(admin, container.dataExporter, viewModelScope))
    }

    /** From Register items or Export data back to the admin's choice screen. */
    fun backToAdminChoice() {
        val admin = when (val current = _screen.value) {
            is AppScreen.Register -> current.user
            is AppScreen.Export -> current.user
            else -> return
        }
        closeSession()
        _screen.value = AppScreen.AdminChoice(admin)
    }

    /**
     * System back: an open session is cancelled (and saved as cancelled); the admin tools go back
     * to the admin's choice screen; anything else goes idle.
     */
    fun onBack() {
        when (val current = _screen.value) {
            is AppScreen.Register, is AppScreen.Export -> backToAdminChoice()
            is AppScreen.Session -> when (current.controller.state.value.phase) {
                SessionPhase.Opening, SessionPhase.Scanning, SessionPhase.Reviewing -> current.controller.cancel()
                else -> endSession()
            }
            else -> endSession()
        }
    }

    /** Goes back to idle without writing anything. Use after an outcome is shown, or to leave admin choice. */
    fun endSession() {
        closeSession()
        _screen.value = AppScreen.Idle
    }

    private fun takeOver(newcomer: User) {
        closeSession() // the old session was already expired by its controller
        enter(newcomer)
    }

    private fun enter(user: User) {
        if (user.role == UserRole.Admin) {
            _screen.value = AppScreen.AdminChoice(user)
        } else {
            startSession(user)
        }
    }

    /** Stops the current screen's controller, if it has one. */
    private fun closeSession() {
        when (val current = _screen.value) {
            is AppScreen.Session -> current.controller.close()
            is AppScreen.Register -> current.controller.close()
            is AppScreen.Export -> current.controller.close()
            else -> Unit
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HarbourApp
                AppViewModel(app.container)
            }
        }
    }
}
