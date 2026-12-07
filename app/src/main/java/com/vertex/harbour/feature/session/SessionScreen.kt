package com.vertex.harbour.feature.session

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vertex.harbour.BuildConfig
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.LineAction
import com.vertex.harbour.core.model.SessionLine
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.CenteredContent
import com.vertex.harbour.core.ui.WindowWidth
import com.vertex.harbour.core.ui.currentWindowWidth
import com.vertex.harbour.core.ui.theme.HarbourNoticeColors
import com.vertex.harbour.core.ui.theme.NoticeColors
import kotlinx.coroutines.delay

private val DEBUG_CODES = listOf(
    "INV-000001", "INV-000002", "INV-000003", "INV-000004",
    "INV-000005", "INV-000006", "INV-000007",
    "4800016644801", // a store barcode: must be rejected, scan the INV label instead
    "NOPE-1",
)

/** Result screens go back to idle by themselves so the next person can tap in. */
private const val RESULT_AUTO_RETURN_MILLIS = 5_000L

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
        if (state.phase == SessionPhase.Scanning) UnitPickerDialog(picker, state.user, controller)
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
            title = "Session confirmed",
            body = "Taken: ${state.taking.size}. Returned: ${state.returning.size}.",
            onDone = onDone,
        )
        SessionPhase.Expired -> ResultScreen(
            title = "Session expired",
            body = "Time ran out before you confirmed. Taken items are marked unverified under " +
                    "your name until they are resolved. Ask an admin to sort them out. " +
                    "Returned items are unchanged.",
            onDone = onDone,
        )
        SessionPhase.OpenFailed -> ResultScreen(
            title = "Couldn't start session",
            body = "Harbour couldn't save a new session. Nothing was recorded. Tap your ID to try again.",
            onDone = onDone,
        )
        SessionPhase.Cancelled -> LaunchedEffect(controller) { currentOnDone() }
        SessionPhase.Opening -> CenteredContent {
            CircularProgressIndicator()
            Text("Starting session…", style = MaterialTheme.typography.bodyLarge)
        }
        SessionPhase.Scanning, SessionPhase.Reviewing -> ActiveSession(state, controller, ::requestCancel)
    }
}

private fun SessionPhase.isActive() =
    this == SessionPhase.Opening || this == SessionPhase.Scanning || this == SessionPhase.Reviewing

@Composable
private fun TakeoverDialog(state: SessionState, newcomer: User, controller: SessionController) {
    AlertDialog(
        onDismissRequest = controller::declineTakeover,
        title = { Text("Device in use") },
        text = {
            Text(
                "${state.user.name}'s session is still open. If you start yours, their session " +
                        "expires and the items they're taking are marked unverified under their name.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = controller::acceptTakeover,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Expire theirs, start mine") }
        },
        dismissButton = {
            TextButton(onClick = controller::declineTakeover) { Text("Wait") }
        },
    )
}

@Composable
private fun ResultScreen(title: String, body: String, onDone: () -> Unit) {
    val currentOnDone by rememberUpdatedState(onDone)
    LaunchedEffect(title) {
        delay(RESULT_AUTO_RETURN_MILLIS)
        currentOnDone()
    }
    CenteredContent {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onDone) { Text("Done") }
        Text(
            "Next person: tap your ID",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ActiveSession(state: SessionState, controller: SessionController, onCancel: () -> Unit) {
    val width = currentWindowWidth()

    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Header(state, onCancel)
            if (width == WindowWidth.Compact) {
                ActionPanel(state, controller, Modifier.fillMaxWidth())
                Lists(state, controller::remove, Modifier.weight(1f).fillMaxWidth())
                Buttons(state, controller, Modifier.fillMaxWidth())
            } else {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ActionPanel(state, controller, Modifier.fillMaxWidth().weight(1f))
                        Buttons(state, controller, Modifier.fillMaxWidth())
                    }
                    Lists(state, controller::remove, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun Header(state: SessionState, onCancel: () -> Unit) {
    val warning = HarbourNoticeColors.warning()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(state.user.name, style = MaterialTheme.typography.titleLarge)
            Text(
                "Time left ${"%d:%02d".format(state.secondsLeft / 60, state.secondsLeft % 60)}",
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.secondsLeft <= 30) warning.content
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun ActionPanel(state: SessionState, controller: SessionController, modifier: Modifier = Modifier) {
    ElevatedCard(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            if (state.phase == SessionPhase.Reviewing) {
                Text("Tap your ID to confirm", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Text(
                    "Check both lists. Nothing is confirmed until you tap.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                NoticeSlot(state.notice, instruction = null)
                if (state.conflictItemIds.isNotEmpty()) {
                    Button(onClick = controller::removeConflicted) { Text("Remove these") }
                }
            } else {
                Text("Scan item codes", style = MaterialTheme.typography.titleMedium)

                BarcodeScannerPreview(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    onBarcodeDetected = controller::onCodeScanned,
                )

                NoticeSlot(
                    state.notice,
                    instruction = "Point the front camera at an item's barcode or QR label.",
                )
            }
            if (BuildConfig.DEBUG) DebugTools(state, controller)
        }
    }
}

/** Shows the latest notice, then fades back to [instruction] unless the notice is sticky. */
@Composable
private fun NoticeSlot(notice: Notice?, instruction: String?) {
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
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) { current ->
        when {
            current != null -> NoticeCard(current.kind, current.text)
            instruction != null -> Text(
                instruction,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun NoticeCard(kind: NoticeKind, text: String) {
    val (colors, icon) = noticeStyle(kind)
    Surface(color = colors.container, contentColor = colors.content, shape = RoundedCornerShape(12.dp)) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun noticeStyle(kind: NoticeKind): Pair<NoticeColors, ImageVector> = when (kind) {
    NoticeKind.Taking -> HarbourNoticeColors.taking() to Icons.Filled.CheckCircle
    NoticeKind.Returning -> HarbourNoticeColors.returning() to Icons.Filled.CheckCircle
    NoticeKind.Warning -> HarbourNoticeColors.warning() to Icons.Filled.Warning
    NoticeKind.Error -> HarbourNoticeColors.error() to Icons.Filled.Close
    NoticeKind.Info -> HarbourNoticeColors.info() to Icons.Filled.Info
}

@Composable
private fun DebugTools(state: SessionState, controller: SessionController) {
    var next by remember { mutableStateOf(0) }
    val mine = if (state.user.role == UserRole.Admin) "DEBUG0002" else "DEBUG0001"
    val other = if (mine == "DEBUG0001") "DEBUG0002" else "DEBUG0001"

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { controller.onCodeScanned(DEBUG_CODES[next++ % DEBUG_CODES.size]) }) {
            Text("Simulate scan (debug)")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { controller.onCardTapped(CardUid(mine)) }) { Text("My card (debug)") }
            OutlinedButton(onClick = { controller.onCardTapped(CardUid(other)) }) { Text("Other card (debug)") }
        }
    }
}

@Composable
private fun Buttons(state: SessionState, controller: SessionController, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.phase == SessionPhase.Reviewing) {
            OutlinedButton(onClick = controller::backToScanning, modifier = Modifier.weight(1f)) {
                Text("Back to scanning")
            }
        } else {
            Button(onClick = controller::finish, modifier = Modifier.weight(1f)) { Text("Finish") }
        }
    }
}

@Composable
private fun Lists(state: SessionState, onRemove: (String) -> Unit, modifier: Modifier = Modifier) {
    val canRemove = state.phase == SessionPhase.Scanning
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LineSection("Taking", HarbourNoticeColors.taking(), state.taking, state.user, canRemove, onRemove)
        LineSection("Returning", HarbourNoticeColors.returning(), state.returning, state.user, canRemove, onRemove)
    }
}

@Composable
private fun LineSection(
    title: String,
    colors: NoticeColors,
    lines: List<SessionLine>,
    me: User,
    canRemove: Boolean,
    onRemove: (String) -> Unit,
) {
    Surface(color = colors.container, contentColor = colors.content, shape = RoundedCornerShape(12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
            Text("$title (${lines.size})", style = MaterialTheme.typography.titleMedium)
        }
    }
    if (lines.isEmpty()) {
        Text("Nothing yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    lines.forEach { line ->
        val flag = flagFor(line, me)
        ListItem(
            headlineContent = { Text(line.item.name) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(line.item.code)
                    if (flag != null) NoticeCard(NoticeKind.Warning, flag)
                }
            },
            trailingContent = {
                if (canRemove) TextButton(onClick = { onRemove(line.item.id) }) { Text("Remove") }
            },
        )
        Divider()
    }
}

/** The odd cases the review should call out (handoff: "held by Ana, returned by you"). */
private fun flagFor(line: SessionLine, me: User): String? {
    if (line.action != LineAction.Return) return null
    val holder = line.prevHolder
    return when {
        holder != null && holder.id != me.id -> "Held by ${holder.name}, returned by you"
        line.item.status == ItemStatus.Unverified -> "Was unverified"
        line.item.status == ItemStatus.Missing -> "Was marked missing"
        else -> null
    }
}

/**
 * Several items share the scanned store barcode (Sue's picker spec). The camera stays live behind
 * it: scanning one of the listed labels picks that unit, any other code closes it. No sound on open.
 */
@Composable
private fun UnitPickerDialog(picker: UnitPicker, me: User, controller: SessionController) {
    AlertDialog(
        onDismissRequest = controller::dismissPicker,
        title = { Text("Which one is it?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${picker.units.size} items share this barcode. Tap the one whose Harbour label matches, or scan the label.")
                // Five 64 dp rows, then it scrolls.
                Column(Modifier.heightIn(max = (64 * 5).dp).verticalScroll(rememberScrollState())) {
                    picker.units.forEach { unit ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .clickable { controller.pickUnit(unit) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(unit.code, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${unit.name} · ${unitStatusText(unit, me)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = controller::dismissPicker) { Text("Cancel") } },
    )
}

private fun unitStatusText(unit: Item, me: User): String = when {
    unit.holder?.id == me.id -> "Held by you"
    unit.holder != null -> "Held by ${unit.holder.name}"
    unit.status == ItemStatus.Available -> "Available"
    unit.status == ItemStatus.Missing -> "Missing"
    else -> "Unverified"
}
