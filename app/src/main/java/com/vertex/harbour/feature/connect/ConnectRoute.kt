package com.vertex.harbour.feature.connect

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.feature.adminchoice.ADMIN_IDLE_TIMEOUT_MILLIS

/** Wiring for Sue's [ConnectScreen]: admin idle timeout. Card taps are ignored on admin screens (user, 2026-12-10). */
@Composable
fun ConnectRoute(
    controller: ConnectController,
    onTimeout: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onTimeout, activity = state) {
        ConnectScreen(state, controller)
    }
}
