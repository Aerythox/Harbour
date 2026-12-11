package com.vertex.harbour

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.feature.adminchoice.AdminChoiceScreen
import com.vertex.harbour.feature.attention.AttentionRoute
import com.vertex.harbour.feature.people.PeopleRoute
import com.vertex.harbour.feature.removeitem.RemoveItemRoute
import com.vertex.harbour.feature.connect.ConnectRoute
import com.vertex.harbour.feature.export.ExportScreen
import com.vertex.harbour.feature.idle.IdleRoute
import com.vertex.harbour.feature.register.RegisterScreen
import com.vertex.harbour.feature.session.SessionScreen

class MainActivity : ComponentActivity() {

    private val cardReader: CardReader
        get() = (application as HarbourApp).container.cardReader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // NFC reader mode only works with the screen on and unlocked. The phone is a fixed
        // station, so keep the screen awake while Harbour is in front.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        setContent {
            HarbourTheme {
                val appViewModel: AppViewModel = viewModel(factory = AppViewModel.Factory)
                val screen by appViewModel.screen.collectAsStateWithLifecycle()
                val pendingTap by appViewModel.pendingTap.collectAsStateWithLifecycle()
                val attentionCount by appViewModel.needsAttentionCount.collectAsStateWithLifecycle(initialValue = 0)

                // The session screen handles back itself while a session is open.
                BackHandler(enabled = screen != AppScreen.Idle) { appViewModel.onBack() }

                when (val current = screen) {
                    AppScreen.Idle -> IdleRoute(
                        onSignedIn = appViewModel::onSignedIn,
                        onConnect = appViewModel::openConnectSetup,
                        pendingTap = pendingTap,
                        onPendingTapConsumed = appViewModel::consumePendingTap,
                        placeLabel = (application as HarbourApp).container.company.placeLabel,
                    )
                    is AppScreen.AdminChoice -> AdminChoiceScreen(
                        user = current.user,
                        onStartSession = { appViewModel.startSession(current.user) },
                        onRegisterItems = { appViewModel.openRegister(current.user) },
                        onExportData = { appViewModel.openExport(current.user) },
                        onCancel = appViewModel::endSession,
                        needsAttentionCount = attentionCount,
                        onNeedsAttention = { appViewModel.openAttention(current.user) },
                        onPeople = { appViewModel.openPeople(current.user) },
                        onRemoveItem = { appViewModel.openRemoveItem(current.user) },
                        onConnect = { appViewModel.openConnect(current.user) },
                    )
                    is AppScreen.People -> PeopleRoute(
                        controller = current.controller,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.Connect -> ConnectRoute(
                        controller = current.controller,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.RemoveItem -> RemoveItemRoute(
                        controller = current.controller,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.Attention -> AttentionRoute(
                        controller = current.controller,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.Register -> RegisterScreen(
                        controller = current.controller,
                        onBack = appViewModel::backToAdminChoice,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.Export -> ExportScreen(
                        controller = current.controller,
                        onBack = appViewModel::backToAdminChoice,
                        onTimeout = appViewModel::endSession,
                    )
                    is AppScreen.Session -> SessionScreen(
                        controller = current.controller,
                        onDone = appViewModel::endSession,
                        onHandOffTap = appViewModel::handOffTap,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cardReader.start(this)
    }

    override fun onPause() {
        cardReader.stop(this)
        super.onPause()
    }
}
