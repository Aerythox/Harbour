package com.vertex.harbour.feature.register

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.CenteredContent
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.feature.adminchoice.ADMIN_IDLE_TIMEOUT_MILLIS
import com.vertex.harbour.feature.session.BarcodeScannerPreview
import kotlinx.coroutines.flow.Flow

/**
 * @param onBack back to the admin choice screen.
 * @param onTimeout no touch for a minute: back to idle.
 */
@Composable
fun RegisterScreen(
    controller: RegisterController,
    taps: Flow<CardUid>,
    onBack: () -> Unit,
    onTimeout: () -> Unit,
    onHandOffTap: (CardUid) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val currentOnHandOffTap by rememberUpdatedState(onHandOffTap)
    LaunchedEffect(taps) { taps.collect { currentOnHandOffTap(it) } }

    BackHandler(enabled = state.step == RegisterStep.EnterName && !state.busy) { controller.rescanBarcode() }

    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onTimeout, activity = state) {
        CenteredContent {
            when (state.step) {
                RegisterStep.ScanBarcode -> ScanStep(state, controller, onBack)
                RegisterStep.EnterName -> NameStep(state, controller)
                RegisterStep.Registered -> DoneStep(state, controller, onBack)
            }
        }
    }
}

@Composable
private fun ScanStep(state: RegisterState, controller: RegisterController, onBack: () -> Unit) {
    Text("Register an item", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(
        "Scan the product's barcode, if it has one. It's for reference only: the item gets its own Harbour label.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    BarcodeScannerPreview(
        modifier = Modifier.fillMaxWidth().height(220.dp),
        onBarcodeDetected = controller::onBarcodeScanned,
    )
    if (state.busy) CircularProgressIndicator()
    ErrorText(state.error)
    Button(onClick = controller::skipBarcode, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text("No barcode")
    }
    TextButton(onClick = onBack) { Text("Back") }
}

@Composable
private fun NameStep(state: RegisterState, controller: RegisterController) {
    Text("Name the item", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    val barcode = state.barcode
    if (barcode != null) {
        Text(
            "Store barcode: $barcode",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.existingUnits > 0) {
            Text(
                if (state.existingUnits == 1) "You already have 1 of these." else "You already have ${state.existingUnits} of these.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    OutlinedTextField(
        value = state.name,
        onValueChange = controller::onNameChange,
        label = { Text("Item name") },
        singleLine = true,
        enabled = !state.busy,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { controller.register() }),
        modifier = Modifier.fillMaxWidth(),
    )
    ErrorText(state.error)
    Button(onClick = controller::register, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        if (state.busy) CircularProgressIndicator(modifier = Modifier.height(20.dp)) else Text("Register item")
    }
    OutlinedButton(onClick = controller::rescanBarcode, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text(if (barcode == null) "Scan a barcode instead" else "Scan again")
    }
}

@Composable
private fun DoneStep(state: RegisterState, controller: RegisterController, onBack: () -> Unit) {
    val item = state.registered ?: return
    Text("Registered", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(item.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(
        item.code,
        style = MaterialTheme.typography.displayMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(
        "Make a label with this code and attach it to the item now. People scan this label, " +
                "not the store barcode.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    // The count sits above the buttons, not in a label: screen readers would repeat it on every focus.
    Text(
        registeredThisTimeText(state.registeredCount),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
    Button(onClick = controller::registerAnother, modifier = Modifier.fillMaxWidth()) {
        Text("Register another")
    }
    TextButton(onClick = onBack) { Text("Done") }
}

/** "1 item registered this time" / "3 items registered this time" (Sue's copy). */
fun registeredThisTimeText(count: Int): String =
    if (count == 1) "1 item registered this time" else "$count items registered this time"

@Composable
private fun ErrorText(error: String?) {
    if (error != null) {
        Text(
            error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
