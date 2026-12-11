package com.vertex.harbour.feature.session

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.heldByText
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.CenteredContent
import com.vertex.harbour.core.ui.WindowWidth
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.ItemRow
import com.vertex.harbour.core.ui.components.LineKind
import com.vertex.harbour.core.ui.components.NextTapBar
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ResultLayout
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.components.SectionLabel
import com.vertex.harbour.core.ui.components.StatusChip
import com.vertex.harbour.core.ui.components.TapPanel
import com.vertex.harbour.core.ui.components.TimerRing
import com.vertex.harbour.core.ui.currentWindowWidth
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.core.ui.theme.StatusColors
import com.vertex.harbour.feature.idle.SyncFooter
import com.vertex.harbour.feature.idle.notSyncingText
import com.vertex.harbour.feature.idle.offlineText
import kotlinx.coroutines.delay

/** Result screens go back to idle by themselves so the next person can tap in. */
private const val RESULT_AUTO_RETURN_SECONDS = 5

/** A non-sticky notice fades back to the instruction after this long. */
private const val NOTICE_VISIBLE_MILLIS = 4_000L

private val RESULT_PHASES = setOf(SessionPhase.Confirmed, SessionPhase.Expired, SessionPhase.OpenFailed)

/**
 * @param onHandOffTap a card tapped on a result screen: end this session and treat the tap as a
 *   new sign-in on the idle screen.
 */
@Composable
fun SessionScreen(
    controller: SessionController,
    onDone: () -> Unit,
    onHandOffTap: (CardUid) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val currentOnDone by rememberUpdatedState(onDone)
    val currentOnHandOffTap by rememberUpdatedState(onHandOffTap)
    val feedback = rememberSessionFeedback()
    val view = LocalView.current
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(controller) {
        controller.taps.collect { uid ->
            if (controller.state.value.phase in RESULT_PHASES) currentOnHandOffTap(uid)
            else controller.onCardTapped(uid)
        }
    }

    // Haptics and sound, once per notice.
    LaunchedEffect(state.notice?.id) {
        when (state.notice?.kind) {
            NoticeKind.Taking, NoticeKind.Returning, NoticeKind.Warning -> feedback.added(view)
            NoticeKind.Error -> feedback.rejected(view)
            NoticeKind.Info, null -> Unit
        }
    }
    LaunchedEffect(state.phase) {
        if (state.phase == SessionPhase.Confirmed) feedback.confirmed(view)
    }
    LaunchedEffect(state.secondsLeft) {
        if (state.phase.isActive() && (state.secondsLeft == 30 || state.secondsLeft == 10)) {
            feedback.timerWarning(view)
        }
    }

    fun requestCancel() {
        if (state.lines.isEmpty()) controller.cancel() else confirmDiscard = true
    }

    BackHandler(enabled = state.phase.isActive()) {
        if (state.phase == SessionPhase.Reviewing) controller.backToScanning() else requestCancel()
    }

    state.takeoverBy?.let { newcomer -> TakeoverDialog(state, newcomer, controller) }
    state.picker?.let { picker ->
        if (state.phase == SessionPhase.Scanning) UnitPickerSheet(picker, state.user, controller)
    }

    if (confirmDiscard && state.phase.isActive()) {
        val count = state.lines.size
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(if (count == 1) "Discard 1 item?" else "Discard $count items?") },
            text = { Text("Nothing from this session will be recorded.") },
            confirmButton = {
                TextButton(
                    onClick = { confirmDiscard = false; controller.cancel() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep scanning") }
            },
        )
    }

    when (state.phase) {
        SessionPhase.Confirmed -> ResultScreen(
            icon = HarbourIcons.Check,
            tile = HarbourTheme.status.taking,
            title = "You're all set",
            body = confirmedText(state.taking.size, state.returning.size),
            onDone = onDone,
        )
        SessionPhase.Expired -> ResultScreen(
            icon = HarbourIcons.Clock,
            tile = HarbourTheme.status.warning,
            title = "Time ran out",
            body = "Nothing was confirmed. Items you were taking are marked unverified under your " +
                    "name until an admin sorts them out. Items you were returning are unchanged.",
            onDone = onDone,
        )
        SessionPhase.OpenFailed -> ResultScreen(
            icon = HarbourIcons.Warning,
            tile = HarbourTheme.status.error,
            title = "Couldn't start your session",
            body = "Harbour couldn't save a new session. Nothing was recorded. Tap your ID to try again.",
            onDone = onDone,
        )
        SessionPhase.Cancelled -> LaunchedEffect(controller) { currentOnDone() }
        SessionPhase.Opening -> CenteredContent {
            CircularProgressIndicator()
            Text("Starting your session…", style = MaterialTheme.typography.bodyLarge)
        }
        SessionPhase.Scanning, SessionPhase.Reviewing -> ActiveSession(state, controller, ::requestCancel)
    }
}

private fun SessionPhase.isActive() =
    this == SessionPhase.Opening || this == SessionPhase.Scanning || this == SessionPhase.Reviewing

private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

private fun confirmedText(taken: Int, returned: Int): String = when {
    taken > 0 && returned > 0 -> "You took ${items(taken)} and returned ${items(returned)}."
    taken > 0 -> "You took ${items(taken)}."
    returned > 0 -> "You returned ${items(returned)}."
    else -> "Nothing changed."
}

@Composable
private fun TakeoverDialog(state: SessionState, newcomer: User, controller: SessionController) {
    AlertDialog(
        onDismissRequest = controller::declineTakeover,
        title = { Text("Someone's still signed in") },
        text = {
            Text(
                "${state.user.displayName}'s session is still open. If you start yours, their session " +
                        "ends and the items they're taking are marked unverified under their name.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = controller::acceptTakeover,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("End theirs, start mine") }
        },
        dismissButton = {
            TextButton(onClick = controller::declineTakeover) { Text("Wait") }
        },
    )
}

/** Confirmed / Expired / Couldn't start: counts down, then goes back to the start on its own. */
@Composable
private fun ResultScreen(icon: ImageVector, tile: StatusColors, title: String, body: String, onDone: () -> Unit) {
    val currentOnDone by rememberUpdatedState(onDone)
    var secondsLeft by remember(title) { mutableIntStateOf(RESULT_AUTO_RETURN_SECONDS) }
    LaunchedEffect(title) {
        while (secondsLeft > 0) {
            delay(1_000)
            secondsLeft--
        }
        currentOnDone()
    }
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        ResultLayout(
            icon = icon,
            tile = tile,
            title = title,
            body = body,
            bottom = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NextTapBar("Next person: tap your ID", "Back to the start in $secondsLeft s")
                    SecondaryAction("Done", onClick = onDone)
                }
            },
        )
    }
}

@Composable
private fun ActiveSession(state: SessionState, controller: SessionController, onCancel: () -> Unit) {
    val width = currentWindowWidth()
    val reviewing = state.phase == SessionPhase.Reviewing

    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(state)
            if (width == WindowWidth.Compact) {
                if (!reviewing) Camera(state, controller, Modifier.fillMaxWidth().height(300.dp))
                Lists(state, controller, Modifier.weight(1f).fillMaxWidth())
                Actions(state, controller, onCancel)
            } else {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(
                        Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (reviewing) Spacer(Modifier.weight(1f))
                        else Camera(state, controller, Modifier.fillMaxWidth().weight(1f))
                        Actions(state, controller, onCancel)
                    }
                    Lists(state, controller, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun Header(state: SessionState) {
    val reviewing = state.phase == SessionPhase.Reviewing
    ScreenHeader(
        title = "${state.user.greetingName}'s session",
        subtitle = if (reviewing) "Check your items, then tap your ID" else "Scan the label on each item",
    ) {
        TimerRing(
            timeLeft = "%d:%02d".format(state.secondsLeft / 60, state.secondsLeft % 60),
            progress = state.secondsLeft / SESSION_SECONDS.toFloat(),
        )
    }
    // Offline is normal: say so quietly, so nobody thinks their scans are being lost.
    when (val sync = state.sync) {
        is SyncFooter.Offline ->
            StatusChip(offlineText(sync.pending), HarbourTheme.status.info, icon = HarbourIcons.CloudOff)
        is SyncFooter.NeedsAdmin, is SyncFooter.Revoked -> {
            val pending = if (sync is SyncFooter.NeedsAdmin) sync.pending else (sync as SyncFooter.Revoked).pending
            StatusChip(notSyncingText(pending), HarbourTheme.status.warning, icon = HarbourIcons.Warning)
        }
        else -> Unit
    }
}

/** The live camera with the latest scan result laid over its bottom edge. */
@Composable
private fun Camera(state: SessionState, controller: SessionController, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(28.dp))) {
        BarcodeScannerPreview(Modifier.fillMaxSize(), onBarcodeDetected = controller::onCodeScanned)
        NoticeSlot(
            state.notice,
            instruction = "Hold the item's label in front of the camera",
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
        )
    }
}

/** Shows the latest notice, then fades back to [instruction] unless the notice is sticky. */
@Composable
private fun NoticeSlot(notice: Notice?, instruction: String?, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(notice) }
    LaunchedEffect(notice?.id) {
        shown = notice
        if (notice != null && !notice.sticky) {
            delay(NOTICE_VISIBLE_MILLIS)
            shown = null
        }
    }

    Crossfade(
        targetState = shown,
        label = "notice",
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) { current ->
        when {
            current != null -> NoticeCard(current.kind, current.text)
            instruction != null -> Surface(
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.72f),
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    instruction,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun NoticeCard(kind: NoticeKind, text: String) {
    val (colors, icon) = noticeStyle(kind)
    Surface(
        color = colors.container,
        contentColor = colors.content,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(700)))
        }
    }
}

@Composable
private fun noticeStyle(kind: NoticeKind): Pair<StatusColors, ImageVector> = when (kind) {
    NoticeKind.Taking -> HarbourTheme.status.taking to HarbourIcons.Check
    NoticeKind.Returning -> HarbourTheme.status.returning to HarbourIcons.Check
    NoticeKind.Warning -> HarbourTheme.status.warning to HarbourIcons.Warning
    NoticeKind.Error -> HarbourTheme.status.error to HarbourIcons.Close
    NoticeKind.Info -> HarbourTheme.status.info to Icons.Filled.Info
}

/** Scanning: Finish + Cancel. Reviewing: conflicts, the orange tap panel, Back to scanning. */
@Composable
private fun ColumnScope.Actions(state: SessionState, controller: SessionController, onCancel: () -> Unit) {
    if (state.phase == SessionPhase.Reviewing) {
        if (state.conflictItemIds.isNotEmpty()) {
            Notice(
                HarbourTheme.status.error,
                HarbourIcons.Warning,
                title = "Some items can't be saved",
                body = "Remove them to confirm the rest.",
            )
            Button(
                onClick = controller::removeConflicted,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text("Remove these") }
        }
        NoticeSlot(state.notice, instruction = null)
        TapPanel("Tap your ID to confirm", "Nothing is saved until you tap.")
        SecondaryAction("Back to scanning", onClick = controller::backToScanning)
    } else {
        val count = state.lines.size
        PrimaryAction(
            text = if (count == 0) "Finish" else "Finish · ${items(count)}",
            onClick = controller::finish,
        )
        SecondaryAction("Cancel", onClick = onCancel)
    }
}

@Composable
private fun Lists(state: SessionState, controller: SessionController, modifier: Modifier = Modifier) {
    val canRemove = state.phase == SessionPhase.Scanning
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.lines.isEmpty()) {
            Text(
                "Nothing scanned yet. Items you take or return show up here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        LineSection(LineKind.Taking, state.taking, state, canRemove, controller::remove)
        LineSection(LineKind.Returning, state.returning, state, canRemove, controller::remove)
    }
}

@Composable
private fun LineSection(
    kind: LineKind,
    lines: List<SessionLine>,
    state: SessionState,
    canRemove: Boolean,
    onRemove: (String) -> Unit,
) {
    if (lines.isEmpty()) return
    SectionLabel(kind, lines.size)
    lines.forEach { line ->
        val conflict = line.item.id in state.conflictItemIds
        ItemRow(
            name = line.item.name,
            code = line.item.code,
            kind = kind,
            heldNote = if (conflict) "Can't be saved" else flagFor(line, state.user),
            onRemove = if (canRemove) ({ onRemove(line.item.id) }) else null,
        )
    }
}

/** The odd cases the review should call out (handoff: "held by Ana, returned by you"). */
private fun flagFor(line: SessionLine, me: User): String? {
    if (line.action != LineAction.Return) return null
    val holder = line.prevHolder
    return when {
        holder != null && holder.id != me.id -> "${heldByText(holder, me)}, returned by you"
        line.item.status == ItemStatus.Unverified -> "Was unverified"
        line.item.status == ItemStatus.Missing -> "Was marked missing"
        else -> null
    }
}

/**
 * Several items share the scanned store barcode (Sue's picker spec). The camera stays live behind
 * it: scanning one of the listed labels picks that unit, any other code closes it. No sound on open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnitPickerSheet(picker: UnitPicker, me: User, controller: SessionController) {
    ModalBottomSheet(
        onDismissRequest = controller::dismissPicker,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Which one is it?",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight(800)),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                "${picker.units.size} items share this barcode. Tap the one whose Harbour label " +
                        "matches, or scan that label.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Five 64 dp rows, then it scrolls.
            Column(
                Modifier.heightIn(max = (72 * 5).dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                picker.units.forEach { unit -> UnitRow(unit, me) { controller.pickUnit(unit) } }
            }
            SecondaryAction("Cancel", onClick = controller::dismissPicker)
        }
    }
}

@Composable
private fun UnitRow(unit: Item, me: User, onClick: () -> Unit) {
    Surface(
        color = HarbourTheme.surfaces.card,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
    ) {
        Column(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(unit.code, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(700)))
            Text(
                "${unit.name} · ${unitStatusText(unit, me)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun unitStatusText(unit: Item, me: User): String = when {
    unit.holder != null -> heldByText(unit.holder, me)
    unit.status == ItemStatus.Available -> "Available"
    unit.status == ItemStatus.Missing -> "Missing"
    unit.status == ItemStatus.Unavailable -> "Unavailable"
    else -> "Unverified"
}
