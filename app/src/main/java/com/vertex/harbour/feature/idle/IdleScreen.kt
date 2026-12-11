package com.vertex.harbour.feature.idle

import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.vertex.harbour.core.ui.hasCameraPermission
import com.vertex.harbour.core.ui.hasFrontCamera
import android.provider.Settings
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.nfc.NfcState
import com.vertex.harbour.core.ui.WindowWidth
import com.vertex.harbour.core.ui.currentWindowWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.vertex.harbour.core.ui.components.EqualRow
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.NfcTarget
import com.vertex.harbour.core.ui.theme.HarbourTheme
import androidx.compose.runtime.rememberUpdatedState
import com.vertex.harbour.core.model.User

/** How long a rejected card's screen stays before returning to idle (Sue, 8 s). */
private const val REJECTED_SECONDS = 8

/** Ask for the camera at most once per app launch, so a refusal isn't nagged on every visit. */
private var cameraAskedThisLaunch = false

@Composable
fun IdleRoute(
    onSignedIn: (User) -> Unit,
    pendingTap: CardUid? = null,
    onPendingTapConsumed: (CardUid) -> Unit = {},
    /** Fresh, unconnected phone: open Connection without an admin (no first-admin setup any more). */
    onConnect: (() -> Unit)? = null,
    /** The company or place name from harbour-company.json, or null. */
    placeLabel: String? = null,
    viewModel: IdleViewModel = viewModel(factory = IdleViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val currentOnSignedIn by rememberUpdatedState(onSignedIn)
    // A rejected card shows CardRejectedScreen for a few seconds (Sue's screen; never shows the card's id).
    // The counter restarts the countdown when the same reason comes again.
    var rejected by remember { mutableStateOf<Pair<Int, IdleEvent.Reason>?>(null) }
    var secondsLeft by remember { mutableIntStateOf(0) }
    LaunchedEffect(rejected) {
        if (rejected == null) return@LaunchedEffect
        for (s in REJECTED_SECONDS downTo 1) {
            secondsLeft = s
            delay(1_000)
        }
        rejected = null
    }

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
                is IdleEvent.SignedIn -> {
                    rejected = null
                    currentOnSignedIn(event.user)
                }
                is IdleEvent.Rejected -> rejected = ((rejected?.first ?: 0) + 1) to event.reason
            }
        }
    }

    rejected?.let { (_, reason) ->
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
            CardRejectedScreen(reason = reason, secondsLeft = secondsLeft)
        }
        return
    }

    // First-admin setup is gone (user, 2026-12-10): admins come only from Directus.
    IdleScreen(
        state = state,
        width = currentWindowWidth(),
        snackbar = snackbar,
        onOpenNfcSettings = { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) },
        onRetryConnect = viewModel::retryConnect,
        onConnect = onConnect,
        placeLabel = placeLabel,
    )
}
/**
 * Idle (canvas screen 1): a teal hero with the orange tap target, the three steps as small tiles,
 * and a status line (sync state, and [placeLabel] if the route gives one). Before the card list
 * has loaded once, shows First run (screen 2) instead.
 */
@Composable
fun IdleScreen(
    state: IdleUiState,
    width: WindowWidth,
    snackbar: SnackbarHostState,
    onOpenNfcSettings: () -> Unit,
    placeLabel: String? = null,
    onRetryConnect: () -> Unit = {},
    /** Fresh phone only: opens the Connection screen without an admin. */
    onConnect: (() -> Unit)? = null,
) {
    val cards = state.cards
    if (cards is CardListState.FirstRun) {
        FirstRunScreen(connecting = cards.connecting, onRetry = onRetryConnect, onConnect = onConnect, problem = cards.problem)
        return
    }
    val canScan = state.nfc == NfcState.Ready || state.nfc == NfcState.Unknown

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Hero(
                state = state,
                canScan = canScan,
                wide = width != WindowWidth.Compact,
                onOpenNfcSettings = onOpenNfcSettings,
                modifier = Modifier.weight(1f),
            )
            Steps()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SyncLine(state.sync)
                if (placeLabel != null) {
                    Text(placeLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** "Synced" / "Syncing · 2 waiting" / "Offline · 3 changes waiting" / "Not syncing · … · tell an admin". Borrowers never see admin reasons. */
@Composable
private fun SyncLine(sync: SyncFooter) {
    val (icon, text) = when (sync) {
        is SyncFooter.Synced -> HarbourIcons.Check to "Synced"
        is SyncFooter.Waiting -> HarbourIcons.Sync to "Syncing · ${sync.pending} waiting"
        is SyncFooter.Offline -> HarbourIcons.CloudOff to offlineText(sync.pending)
        is SyncFooter.NeedsAdmin -> HarbourIcons.Warning to "${notSyncingText(sync.pending)} · tell an admin"
        SyncFooter.NotConnected -> HarbourIcons.CloudOff to "Not connected · this phone works offline only"
        is SyncFooter.Revoked -> HarbourIcons.Warning to "${notSyncingText(sync.pending)} · tell an admin"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A sync error (not plain offline): it must not look like normal offline, or nobody fixes it. */
internal fun notSyncingText(pending: Int) = when (pending) {
    0 -> "Not syncing"
    1 -> "Not syncing · 1 change waiting"
    else -> "Not syncing · $pending changes waiting"
}

internal fun offlineText(pending: Int) = when (pending) {
    0 -> "Offline"
    1 -> "Offline · 1 change waiting"
    else -> "Offline · $pending changes waiting"
}

/** The teal top: logo, tap target, headline. Scrolls if a small or zoomed screen runs out of room. */
@Composable
private fun Hero(
    state: IdleUiState,
    canScan: Boolean,
    wide: Boolean,
    onOpenNfcSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = Color.White,
        shape = RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints {
            val viewport = maxHeight
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport)
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 28.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(shape = RoundedCornerShape(11.dp), color = Color.White, contentColor = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(34.dp)) {
                        Box(contentAlignment = Alignment.Center) { Text("H", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800))) }
                    }
                    Text("Harbour", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800), fontSize = 22.sp))
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    if (wide) {
                        Row(Modifier.widthIn(max = 960.dp), horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                            TapTarget(state, 260.dp, canScan)
                            Message(state, centered = false, onOpenNfcSettings, Modifier.weight(1f))
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(30.dp)) {
                            TapTarget(state, 208.dp, canScan)
                            Message(state, centered = true, onOpenNfcSettings, Modifier.widthIn(max = 480.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The pulsing tap target, or a spinner in the same spot while a tapped card is being checked. */
@Composable
private fun TapTarget(state: IdleUiState, size: androidx.compose.ui.unit.Dp, canScan: Boolean) {
    if (!state.checkingCard) {
        NfcTarget(size = size, active = canScan)
        return
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Surface(shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(size * 0.79f)) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onTertiary,
                    strokeWidth = 6.dp,
                    modifier = Modifier.size(size * 0.36f),
                )
            }
        }
    }
}

@Composable
private fun Steps() {
    EqualRow {
        listOf("Tap your ID", "Scan labels", "Tap to confirm").forEachIndexed { i, label ->
            Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(18.dp), modifier = Modifier.weight(1f)) {
                Column(Modifier.padding(horizontal = 6.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${i + 1}", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight(800), fontSize = 22.sp), color = MaterialTheme.colorScheme.tertiary)
                    Text(label, style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun Message(
    state: IdleUiState,
    centered: Boolean,
    onOpenNfcSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (title, body) = if (state.checkingCard) "Checking your card…" to "One moment." else when (state.nfc) {
        NfcState.Ready, NfcState.Unknown ->
            "Tap your ID" to "Hold your card against the back of the phone."
        NfcState.Disabled ->
            "NFC is turned off" to "Turn on NFC so the phone can read your ID card."
        NfcState.Unavailable ->
            "NFC not available" to "This device can't read ID cards."
    }
    val align = if (centered) TextAlign.Center else TextAlign.Start

    Column(
        modifier = modifier,
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight(800), fontSize = 52.sp, lineHeight = 54.sp),
            textAlign = align,
            modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
        )
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = align)
        if (state.nfc == NfcState.Disabled) {
            Button(
                onClick = onOpenNfcSettings,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = MaterialTheme.colorScheme.primaryContainer),
            ) { Text("Open NFC settings") }
        }
    }
}
