package com.vertex.harbour.feature.adminchoice

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.CenteredContent
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.core.ui.NoticeBanner
import com.vertex.harbour.core.ui.theme.HarbourNoticeColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.Flow

/** Admin screens go back to idle after this long without a touch (Sue's spec). */
const val ADMIN_IDLE_TIMEOUT_MILLIS = 60_000L

/**
 * @param taps card taps while this screen is showing. Any tap ends the admin screen and is
 *   handed to the idle screen as a new sign-in, via [onHandOffTap].
 */
@Composable
fun AdminChoiceScreen(
    user: User,
    /** Just created by first-run setup: show the welcome notice. */
    welcome: Boolean = false,
    taps: Flow<CardUid>,
    onStartSession: () -> Unit,
    onRegisterItems: () -> Unit,
    onExportData: () -> Unit,
    onCancel: () -> Unit,
    onHandOffTap: (CardUid) -> Unit,
) {
    val currentOnHandOffTap by rememberUpdatedState(onHandOffTap)
    LaunchedEffect(taps) {
        taps.collect { currentOnHandOffTap(it) }
    }

    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onCancel) {
        CenteredContent {
            Text(
                "Hi, ${user.name}",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            if (welcome) {
                NoticeBanner(
                    colors = HarbourNoticeColors.info(),
                    icon = Icons.Filled.Info,
                    text = "You're the Harbour admin. Register items to get started.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(
                "What would you like to do?",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onStartSession, modifier = Modifier.fillMaxWidth()) {
                Text("Start session")
            }
            FilledTonalButton(onClick = onRegisterItems, modifier = Modifier.fillMaxWidth()) {
                Text("Register items")
            }
            FilledTonalButton(onClick = onExportData, modifier = Modifier.fillMaxWidth()) {
                Text("Export data")
            }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
