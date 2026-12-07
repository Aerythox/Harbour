package com.vertex.harbour.feature.idle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.ui.CenteredContent
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.core.ui.NoticeBanner
import com.vertex.harbour.core.ui.theme.HarbourNoticeColors
import com.vertex.harbour.feature.adminchoice.ADMIN_IDLE_TIMEOUT_MILLIS

/** First-run setup (Sue's spec, 2026-12-07). 60 s without a touch cancels; typing counts. */
@Composable
fun FirstAdminScreen(setup: FirstAdminSetup, signIn: CardSignIn) {
    BackHandler(enabled = !setup.busy) {
        if (setup.step == FirstAdminStep.Name) signIn.backToConfirm() else signIn.cancelSetup()
    }

    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = signIn::cancelSetup, activity = setup) {
        CenteredContent {
            when (setup.step) {
                FirstAdminStep.Confirm -> ConfirmStep(signIn)
                FirstAdminStep.Name -> NameStep(setup, signIn)
            }
        }
    }
}

@Composable
private fun ConfirmStep(signIn: CardSignIn) {
    Text("Set up Harbour", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(
        "No admin is set up yet. Make this card the Harbour admin? Admins register items and export data.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    NoticeBanner(
        colors = HarbourNoticeColors.warning(),
        icon = Icons.Filled.Warning,
        text = "Only continue if you're in charge of Harbour. Until an admin exists, any new card can claim this.",
    )
    Button(onClick = signIn::confirmAdmin, modifier = Modifier.fillMaxWidth()) { Text("Make me admin") }
    TextButton(onClick = signIn::cancelSetup) { Text("Cancel") }
}

@Composable
private fun NameStep(setup: FirstAdminSetup, signIn: CardSignIn) {
    Text("Your name", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(
        "Shown on items you hold and in the records.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    OutlinedTextField(
        value = setup.name,
        onValueChange = signIn::onNameChange,
        label = { Text("Name") },
        singleLine = true,
        enabled = !setup.busy,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { signIn.finishSetup() }),
        modifier = Modifier.fillMaxWidth(),
    )
    setup.error?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Button(onClick = signIn::finishSetup, enabled = !setup.busy, modifier = Modifier.fillMaxWidth()) {
        if (setup.busy) CircularProgressIndicator(modifier = Modifier.height(20.dp)) else Text("Finish setup")
    }
    TextButton(onClick = signIn::backToConfirm, enabled = !setup.busy) { Text("Back") }
}
