package com.vertex.harbour

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.feature.attention.AttentionController
import com.vertex.harbour.feature.connect.ConnectController
import com.vertex.harbour.feature.export.ExportController
import com.vertex.harbour.feature.people.PeopleController
import com.vertex.harbour.feature.removeitem.RemoveItemController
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
    data class AdminChoice(val user: User) : AppScreen
    data class Session(val controller: SessionController) : AppScreen
    data class Register(val user: User, val controller: RegisterController) : AppScreen
    data class Export(val user: User, val controller: ExportController) : AppScreen
    data class Attention(val user: User, val controller: AttentionController) : AppScreen
    data class People(val user: User, val controller: PeopleController) : AppScreen
    data class RemoveItem(val user: User, val controller: RemoveItemController) : AppScreen
    /** [user] null: a fresh, unconnected phone opened Connection from First run, without an admin. */
    data class Connect(val user: User?, val controller: ConnectController) : AppScreen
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
            syncFooter = container.syncFooter,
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

    /** Expired sessions waiting for an admin; Admin choice shows the count on its button. */
    val needsAttentionCount: Flow<Int> = container.expiredSessions.count

    fun openAttention(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.Attention(
            admin,
            AttentionController(admin, container.expiredSessions, viewModelScope, onBack = ::backToAdminChoice),
        )
    }

    fun openPeople(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.People(
            admin,
            PeopleController(admin, container.peopleDirectory, viewModelScope, onBack = ::backToAdminChoice),
        )
    }

    fun openRemoveItem(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.RemoveItem(
            admin,
            RemoveItemController(admin, container.itemRemoval, viewModelScope, onBack = ::backToAdminChoice),
        )
    }

    fun openConnect(admin: User) {
        if (admin.role != UserRole.Admin) return
        closeSession()
        _screen.value = AppScreen.Connect(
            admin,
            ConnectController(container.connectionPort, viewModelScope, onBack = ::backToAdminChoice),
        )
    }

    /** Fresh phone only (no card list yet, not connected): Connection without an admin. */
    /**
     * First run, no admin needed: allowed until the card list has loaded once, because until then
     * nobody can sign in, even on a phone "connected" to an address it can't reach.
     */
    fun openConnectSetup() {
        viewModelScope.launch {
            if (_screen.value != AppScreen.Idle) return@launch
            val cardsLoaded = container.database.syncDao().stateFlow().first().cardCacheAt != null
            if (container.sync.isConnected && cardsLoaded) return@launch
            _screen.value = AppScreen.Connect(null, ConnectController(container.connectionPort, viewModelScope, onBack = ::endSession))
        }
    }

    /** From Register items or Export data back to the admin's choice screen. */
    fun backToAdminChoice() {
        val admin = when (val current = _screen.value) {
            is AppScreen.Register -> current.user
            is AppScreen.Export -> current.user
            is AppScreen.Attention -> current.user
            is AppScreen.People -> current.user
            is AppScreen.RemoveItem -> current.user
            is AppScreen.Connect -> current.user ?: return endSession()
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
            is AppScreen.Register, is AppScreen.Export, is AppScreen.Attention, is AppScreen.People,
            is AppScreen.RemoveItem, is AppScreen.Connect -> backToAdminChoice()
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
