package com.vertex.harbour.feature.register

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ResultLayout
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.feature.adminchoice.ADMIN_IDLE_TIMEOUT_MILLIS
import com.vertex.harbour.feature.session.BarcodeScannerPreview
import com.vertex.harbour.feature.session.ScanFormats
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.flow.Flow

/**
 * @param onBack back to the admin choice screen.
 * @param onTimeout no touch for a minute: back to idle.
 */
@Composable
fun RegisterScreen(
    controller: RegisterController,
    onBack: () -> Unit,
    onTimeout: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()

    BackHandler(enabled = (state.step == RegisterStep.EnterName || state.step == RegisterStep.ScanQr) && !state.busy) {
        if (state.step == RegisterStep.ScanQr) controller.cancelQr() else controller.rescanBarcode()
    }

    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onTimeout, activity = state) {
        when (state.step) {
            RegisterStep.ScanBarcode -> PageColumn { ScanStep(state, controller, onBack) }
            RegisterStep.ScanQr -> PageColumn { QrStep(state, controller) }
            RegisterStep.EnterName -> PageColumn { NameStep(state, controller) }
            RegisterStep.Registered -> DoneStep(state, controller, onBack)
        }
    }
}

@Composable
private fun ScanStep(state: RegisterState, controller: RegisterController, onBack: () -> Unit) {
    ScreenHeader("Register an item", "Step 1 of 2 · Barcode or QR code")
    Text(
        "Scan the product's barcode, if it has one. It's for reference only: the item gets its own Harbour label.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Box(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(28.dp))) {
        BarcodeScannerPreview(
            Modifier.fillMaxWidth().height(260.dp),
            formats = ScanFormats.StoreBarcodes,
            onBarcodeDetected = controller::onBarcodeScanned,
        )
    }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    ErrorNotice(state.error)
    PrimaryAction("No barcode", onClick = controller::skipBarcode, enabled = !state.busy)
    OutlinedButton(
        onClick = controller::scanQr,
        enabled = !state.busy,
        shape = RoundedCornerShape(30.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Icon(HarbourIcons.Scan, contentDescription = null, modifier = Modifier.size(20.dp))
        Text("Use the item's own QR code", modifier = Modifier.padding(start = 8.dp))
    }
    SecondaryAction("Back", onClick = onBack)
}

/** The item already carries a QR code: its content becomes the Harbour code, so no INV label is made. */
@Composable
private fun QrStep(state: RegisterState, controller: RegisterController) {
    ScreenHeader("Scan the item's QR code", "Step 1 of 2 · QR code")
    Text(
        "This QR code becomes the item's Harbour label. People scan it to take or return the item.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Box(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(28.dp))) {
        BarcodeScannerPreview(
            Modifier.fillMaxWidth().height(260.dp),
            formats = ScanFormats.QrOnly,
            onBarcodeDetected = controller::onQrScanned,
        )
    }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    ErrorNotice(state.error)
    SecondaryAction("Use a barcode instead", onClick = controller::cancelQr)
}

@Composable
private fun NameStep(state: RegisterState, controller: RegisterController) {
    ScreenHeader("Name the item", "Step 2 of 2 · What people will see")
    val barcode = state.barcode
    val tagCode = state.tagCode
    if (tagCode != null) {
        Notice(
            colors = HarbourTheme.status.info,
            icon = HarbourIcons.Scan,
            title = "QR code",
            body = tagCode,
        )
    }
    if (barcode != null) {
        Notice(
            colors = HarbourTheme.status.info,
            icon = HarbourIcons.Scan,
            title = "Store barcode $barcode",
            body = when (state.existingUnits) {
                0 -> null
                1 -> "You already have 1 of these."
                else -> "You already have ${state.existingUnits} of these."
            },
        )
    }
    OutlinedTextField(
        value = state.name,
        onValueChange = controller::onNameChange,
        label = { Text("Item name") },
        placeholder = { Text("e.g. Cordless drill") },
        singleLine = true,
        enabled = !state.busy,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { controller.register() }),
        modifier = Modifier.fillMaxWidth(),
    )
    ErrorNotice(state.error)
    PrimaryAction(
        text = if (state.busy) "Registering…" else "Register item",
        onClick = controller::register,
        enabled = !state.busy,
    )
    SecondaryAction(
        when {
            tagCode != null -> "Scan the QR code again"
            barcode == null -> "Scan a barcode instead"
            else -> "Scan again"
        },
        onClick = controller::rescanBarcode,
    )
}

@Composable
private fun DoneStep(state: RegisterState, controller: RegisterController, onBack: () -> Unit) {
    val item = state.registered ?: return
    Surface(color = MaterialTheme.colorScheme.surface) {
        ResultLayout(
            icon = HarbourIcons.Check,
            tile = HarbourTheme.status.taking,
            title = "Registered",
            body = if (state.tagCode != null) {
                "The item's own QR code is its Harbour label. People scan it to take or return the item."
            } else {
                "Make a label with this code and attach it to the item now. People scan this label, " +
                        "not the store barcode."
            },
            extra = { LabelCard(item.name, item.code, isQr = state.tagCode != null) },
            bottom = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The count sits above the buttons, not in a label: screen readers would repeat it on every focus.
                    Text(
                        registeredThisTimeText(state.registeredCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PrimaryAction("Register another", onClick = controller::registerAnother)
                    SecondaryAction("Done", onClick = onBack)
                }
            },
        )
    }
}

/**
 * Looks like the label to make: the name small, the INV code big. A QR item shows "QR code" and
 * its content smaller, since it can be up to 64 characters.
 */
@Composable
private fun LabelCard(name: String, code: String, isQr: Boolean = false) {
    Surface(
        color = HarbourTheme.surfaces.card,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            if (isQr) {
                Text("QR code", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                code,
                style = if (isQr) {
                    MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800))
                } else {
                    MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight(800))
                },
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** "1 item registered this time" / "3 items registered this time" (Sue's copy). */
fun registeredThisTimeText(count: Int): String =
    if (count == 1) "1 item registered this time" else "$count items registered this time"

@Composable
private fun ErrorNotice(error: String?) {
    if (error != null) {
        Notice(
            colors = HarbourTheme.status.error,
            icon = HarbourIcons.Warning,
            title = error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
