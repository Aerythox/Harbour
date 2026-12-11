package com.vertex.harbour.feature.idle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.NextTapBar
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.components.ResultLayout
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.core.ui.theme.StatusColors

/**
 * Screen 2: fresh install, no card list yet. Card taps can't work until it connects once.
 * [onConnect] opens the Connection screen; it's offered here without an admin because no admin
 * card can be recognised before the first connection. Null hides it (already set up, just failing).
 */
@Composable
fun FirstRunScreen(
    connecting: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onConnect: (() -> Unit)? = null,
    /** Set after a failed try: "Can't find the server address" / "Can't reach the server". */
    problem: String? = null,
) {
    if (problem != null) {
        UnreachableScreen(problem, connecting, onRetry, onConnect, modifier)
        return
    }
    val scheme = MaterialTheme.colorScheme
    ResultLayout(
        icon = HarbourIcons.Sync,
        tile = StatusColors(scheme.primaryContainer, scheme.secondaryContainer, scheme.primaryContainer),
        title = "Connect once to get started",
        body = if (onConnect != null) {
            "Harbour needs to connect once to load ID cards. After that, it works offline too. " +
                    "You'll need the address and this phone's key from whoever manages Harbour."
        } else {
            "Harbour needs to connect once to load ID cards. After that, it works offline too."
        },
        modifier = modifier,
        extra = {
            Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(18.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (connecting) HarbourIcons.Sync else HarbourIcons.CloudOff, null, Modifier.size(22.dp), tint = scheme.onSurfaceVariant)
                    Text(if (connecting) "Connecting…" else "No connection yet", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
        },
        bottom = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onConnect != null) {
                    PrimaryAction("Connect this phone", onConnect, enabled = !connecting)
                    SecondaryAction(if (connecting) "Connecting…" else "Try again", onRetry)
                } else {
                    PrimaryAction(if (connecting) "Connecting…" else "Try again", onRetry, enabled = !connecting)
                }
            }
        },
    )
}

/** First run, but the try failed: say what's wrong and lead with fixing the address. */
@Composable
private fun UnreachableScreen(
    problem: String,
    connecting: Boolean,
    onRetry: () -> Unit,
    onConnect: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val notFound = problem.startsWith("Can't find")
    ResultLayout(
        icon = HarbourIcons.CloudOff,
        tile = HarbourTheme.status.warning,
        title = problem,
        body = if (notFound) {
            "This phone can't find the server at the saved address. Check the address, or join the network the server is on."
        } else {
            "The server didn't answer. Check that it's running and that this phone is on the same network."
        },
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        bottom = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onConnect != null) {
                    PrimaryAction("Change address", onConnect, enabled = !connecting)
                    SecondaryAction(if (connecting) "Trying…" else "Try again", onRetry)
                } else {
                    PrimaryAction(if (connecting) "Trying…" else "Try again", onRetry, enabled = !connecting)
                }
            }
        },
    )
}

/**
 * Screen 3: a tapped card that Harbour won't accept. Goes back to Idle by itself after
 * [secondsLeft]. The card number is never shown (it's an ID).
 */
@Composable
fun CardRejectedScreen(reason: IdleEvent.Reason, secondsLeft: Int, modifier: Modifier = Modifier) {
    val (title, body) = when (reason) {
        IdleEvent.Reason.Inactive ->
            "This card isn't active" to "This card isn't active for Harbour. Check with whoever issues ID cards."
        IdleEvent.Reason.NotRegistered ->
            "Harbour doesn't know this card" to "This card isn't on Harbour's list yet. Check with whoever issues ID cards."
        IdleEvent.Reason.Paused ->
            "Access paused" to "Your Harbour access is paused. Ask an admin."
    }
    val error = HarbourTheme.status.error
    ResultLayout(
        icon = HarbourIcons.CardOff,
        tile = StatusColors(error.color, error.container, error.color),
        title = title,
        body = body,
        titleColor = error.content,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        bottom = { NextTapBar("Try another card", "Back to the start in $secondsLeft s") },
    )
}
