package com.vertex.harbour.feature.idle

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.vertex.harbour.core.ui.hasCameraPermission
import com.vertex.harbour.core.ui.hasFrontCamera
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.nfc.NfcState
import com.vertex.harbour.core.ui.WindowWidth
import com.vertex.harbour.core.ui.currentWindowWidth
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberUpdatedState
import com.vertex.harbour.BuildConfig
import com.vertex.harbour.core.model.User

/** Ask for the camera at most once per app launch, so a refusal isn't nagged on every visit. */
private var cameraAskedThisLaunch = false

/**
 * @param onFirstAdminCreated a card was just made the first admin: open Admin choice with a welcome.
 */
@Composable
fun IdleRoute(
    onSignedIn: (User) -> Unit,
    onFirstAdminCreated: (User) -> Unit = onSignedIn,
    pendingTap: CardUid? = null,
    onPendingTapConsumed: (CardUid) -> Unit = {},
    viewModel: IdleViewModel = viewModel(factory = IdleViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val signIn by viewModel.signIn.state.collectAsStateWithLifecycle()
    val currentOnFirstAdminCreated by rememberUpdatedState(onFirstAdminCreated)

    // Whether an admin exists can change on other screens (or not at all): re-check on every visit.
    LaunchedEffect(Unit) { viewModel.signIn.refresh() }
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val currentOnSignedIn by rememberUpdatedState(onSignedIn)

    // Ask for the camera here, before anyone starts a timed session (Sue's review, item 8).
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (!cameraAskedThisLaunch && context.hasFrontCamera() && !context.hasCameraPermission()) {
            cameraAskedThisLaunch = true
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.taps.collect { viewModel.onCardTapped(it) }
    }

    // A card tapped on a result or admin screen counts as a sign-in here.
    LaunchedEffect(pendingTap) {
        pendingTap?.let {
            onPendingTapConsumed(it)
            viewModel.onCardTapped(it)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is IdleEvent.SignedIn ->
                    if (event.firstAdmin) currentOnFirstAdminCreated(event.user) else currentOnSignedIn(event.user)
                is IdleEvent.Rejected -> {
                    val text = when (event.reason) {
                        IdleEvent.Reason.NotRegistered -> "This card isn't registered. Ask an admin to register it."
                        IdleEvent.Reason.Inactive -> "This card isn't active. Ask an admin."
                    }
                    snackbar.currentSnackbarData?.dismiss()
                    launch {
                        snackbar.showSnackbar(
                            if (BuildConfig.DEBUG) "$text (${event.uid.value})" else text,
                        )
                    }
                }
            }
        }
    }

    val setup = signIn.setup
    if (setup != null) {
        FirstAdminScreen(setup = setup, signIn = viewModel.signIn)
    } else {
        IdleScreen(
            state = state,
            needsFirstAdmin = signIn.needsFirstAdmin,
            width = currentWindowWidth(),
            snackbar = snackbar,
            onOpenNfcSettings = { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) },
            onSimulateTap = viewModel::onSimulateTap,
        )
    }
}
@Composable
fun IdleScreen(
    state: IdleUiState,
    needsFirstAdmin: Boolean,
    width: WindowWidth,
    snackbar: SnackbarHostState,
    onOpenNfcSettings: () -> Unit,
    onSimulateTap: () -> Unit,
) {
    val canScan = state.nfc == NfcState.Ready || state.nfc == NfcState.Unknown

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val viewportHeight = maxHeight
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = viewportHeight)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (width == WindowWidth.Compact) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(32.dp),
                    ) {
                        TapPrompt(active = canScan, size = 220.dp)
                        Message(
                            state = state,
                            needsFirstAdmin = needsFirstAdmin,
                            centered = true,
                            onOpenNfcSettings = onOpenNfcSettings,
                            onSimulateTap = onSimulateTap,
                            modifier = Modifier.widthIn(max = 480.dp),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.widthIn(max = 960.dp),
                        horizontalArrangement = Arrangement.spacedBy(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TapPrompt(active = canScan, size = 280.dp)
                        Message(
                            state = state,
                            needsFirstAdmin = needsFirstAdmin,
                            centered = false,
                            onOpenNfcSettings = onOpenNfcSettings,
                            onSimulateTap = onSimulateTap,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TapPrompt(active: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 2400, easing = LinearEasing)),
        label = "ring",
    )
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline

    Canvas(modifier.size(size)) {
        val maxRadius = this.size.minDimension / 2
        if (active) {
            repeat(3) { i ->
                val p = (progress + i / 3f) % 1f
                drawCircle(
                    color = color.copy(alpha = (1f - p) * 0.35f),
                    radius = maxRadius * (0.35f + 0.65f * p),
                    center = center,
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
        }
        val cardWidth = maxRadius * 0.9f
        val cardHeight = cardWidth * 0.63f
        drawRoundRect(
            color = color,
            topLeft = Offset(center.x - cardWidth / 2, center.y - cardHeight / 2),
            size = Size(cardWidth, cardHeight),
            cornerRadius = CornerRadius(12.dp.toPx()),
            style = Stroke(width = 4.dp.toPx()),
        )
    }
}

@Composable
private fun Message(
    state: IdleUiState,
    needsFirstAdmin: Boolean,
    centered: Boolean,
    onOpenNfcSettings: () -> Unit,
    onSimulateTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (title, body) = when (state.nfc) {
        NfcState.Ready, NfcState.Unknown ->
            "Tap your ID" to "Hold your ID card against the back of the phone to begin."
        NfcState.Disabled ->
            "NFC is turned off" to "Turn on NFC so the phone can read your ID card."
        NfcState.Unavailable ->
            "NFC not available" to "This device can't read ID cards."
    }
    val align = if (centered) TextAlign.Center else TextAlign.Start

    Column(
        modifier = modifier,
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = align)
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = align,
        )
        if (needsFirstAdmin) {
            Text(
                "New install: the first card tapped sets up the Harbour admin.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = align,
            )
        }
        if (state.nfc == NfcState.Disabled) {
            Button(onClick = onOpenNfcSettings) { Text("Open NFC settings") }
        }
        if (state.showDebugTools) {
            OutlinedButton(onClick = onSimulateTap) { Text("Simulate ID tap (debug)") }
        }
    }
}