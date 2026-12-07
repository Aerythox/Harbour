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

                // The session screen handles back itself while a session is open.
                BackHandler(enabled = screen != AppScreen.Idle) { appViewModel.onBack() }

                when (val current = screen) {
                    AppScreen.Idle -> IdleRoute(
                        onSignedIn = appViewModel::onSignedIn,
                        onFirstAdminCreated = appViewModel::onFirstAdminCreated,
                        pendingTap = pendingTap,
                        onPendingTapConsumed = appViewModel::consumePendingTap,
                    )
                    is AppScreen.AdminChoice -> AdminChoiceScreen(
                        user = current.user,
                        welcome = current.welcome,
                        taps = appViewModel.cardTaps,
                        onStartSession = { appViewModel.startSession(current.user) },
                        onRegisterItems = { appViewModel.openRegister(current.user) },
                        onExportData = { appViewModel.openExport(current.user) },
                        onCancel = appViewModel::endSession,
                        onHandOffTap = appViewModel::handOffTap,
                    )
                    is AppScreen.Register -> RegisterScreen(
                        controller = current.controller,
                        taps = appViewModel.cardTaps,
                        onBack = appViewModel::backToAdminChoice,
                        onTimeout = appViewModel::endSession,
                        onHandOffTap = appViewModel::handOffTap,
                    )
                    is AppScreen.Export -> ExportScreen(
                        controller = current.controller,
                        taps = appViewModel.cardTaps,
                        onBack = appViewModel::backToAdminChoice,
                        onTimeout = appViewModel::endSession,
                        onHandOffTap = appViewModel::handOffTap,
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
