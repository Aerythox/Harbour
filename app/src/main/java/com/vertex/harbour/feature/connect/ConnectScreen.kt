package com.vertex.harbour.feature.connect

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val WHEN_FORMAT = DateTimeFormatter.ofPattern("d MMM, HH:mm")

private fun whenText(millis: Long): String =
    WHEN_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun waitingText(n: Int) = when (n) {
    0 -> "Nothing waiting to send."
    1 -> "1 change waiting to send."
    else -> "$n changes waiting to send."
}

/**
 * Admin "Connection": link this phone to Harbour's database once. Harbour works offline either
 * way; connecting lets changes reach the database and new ID cards reach the phone.
 * The key is masked by default and never shown back after saving (the field stays as typed only
 * while editing).
 */
@Composable
fun ConnectScreen(state: ConnectState, actions: ConnectActions) {
    BackHandler { if (state.editing) actions.cancelChange() else actions.back() }
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    var showKey by rememberSaveable { mutableStateOf(false) }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text("Disconnect this phone?") },
            text = {
                Text(
                    "Harbour keeps working offline. Changes wait on this phone until it's connected again. " +
                            "You'll need the address and key to reconnect.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmDisconnect = false; actions.disconnect() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Disconnect") }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Stay connected") } },
        )
    }

    PageColumn {
        val showForm = !state.connected || state.editing
        ScreenHeader(
            "Connection",
            when {
                state.editing -> "Change the address"
                state.connected -> "This phone is connected"
                else -> "Connect this phone once"
            },
        )

        if (!showForm) {
            Notice(
                colors = HarbourTheme.status.taking,
                icon = HarbourIcons.Sync,
                title = state.lastSyncAt?.let { "Last synced ${whenText(it)}" } ?: "Connected, not synced yet",
                body = waitingText(state.waiting),
            )
            if (state.insecure) {
                Text(
                    "This connection isn't encrypted. Switch to an https address when one is available.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.problem?.let {
                Notice(HarbourTheme.status.warning, HarbourIcons.Warning, title = it)
            }
            state.error?.let { ErrorNotice(it) }
            if (state.testing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.problem != null) {
                // Can't reach the server: fixing the address is the likely way out, so it leads.
                PrimaryAction("Change address", onClick = actions::changeAddress, enabled = !state.testing)
                SecondaryAction(if (state.testing) "Trying…" else "Try again", onClick = actions::syncNow)
            } else {
                PrimaryAction(
                    text = if (state.testing) "Syncing…" else "Sync now",
                    onClick = actions::syncNow,
                    enabled = !state.testing,
                )
                SecondaryAction("Change address", onClick = actions::changeAddress)
            }
            SecondaryAction("Disconnect this phone", onClick = { confirmDisconnect = true })
        } else {
            Text(
                if (state.editing) {
                    "Enter the new address and this phone's key again. The current connection stays until the new one " +
                            "checks out, and nothing waiting to send is lost."
                } else {
                    "Harbour works offline. Connecting lets changes reach the database and new ID cards reach this phone. " +
                            "Enter the address and this phone's key from whoever manages Harbour."
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.waiting > 0) {
                Notice(HarbourTheme.status.info, HarbourIcons.CloudOff, title = waitingText(state.waiting))
            }
            OutlinedTextField(
                value = state.url,
                onValueChange = actions::urlChange,
                label = { Text("Address") },
                supportingText = if (state.insecure) {
                    { Text("Not encrypted. Use an https address when one is available.") }
                } else null,
                singleLine = true,
                enabled = !state.testing,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.token,
                onValueChange = actions::tokenChange,
                label = { Text("Phone key") },
                singleLine = true,
                enabled = !state.testing,
                shape = RoundedCornerShape(16.dp),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrect = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (state.canConnect) actions.connect() }),
                modifier = Modifier.fillMaxWidth(),
            )
            state.error?.let { ErrorNotice(it) }
            if (state.testing) LinearProgressIndicator(Modifier.fillMaxWidth())
            PrimaryAction(
                text = if (state.testing) "Checking…" else if (state.editing) "Save and connect" else "Connect",
                onClick = actions::connect,
                enabled = state.canConnect,
            )
            if (state.editing) SecondaryAction("Cancel", onClick = actions::cancelChange)
        }
        SecondaryAction("Back", onClick = actions::back)
    }
}

@Composable
private fun ErrorNotice(text: String) {
    Notice(
        colors = HarbourTheme.status.error,
        icon = HarbourIcons.Warning,
        title = text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
