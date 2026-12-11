package com.vertex.harbour.feature.attention

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val WHEN_FORMAT = DateTimeFormatter.ofPattern("d MMM, HH:mm")

private fun whenText(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    WHEN_FORMAT.format(Instant.ofEpochMilli(millis).atZone(zone))

/**
 * Admin "Needs attention": each entry is one card with its own one-tap answers. Wording avoids
 * blame: a session "ran out", a conflict is the phone and server "disagreeing".
 */
@Composable
fun AttentionScreen(state: AttentionState, actions: AttentionActions) {
    BackHandler { actions.back() }

    PageColumn {
        val count = state.entries.size
        ScreenHeader(
            title = "Needs attention",
            subtitle = when {
                state.loading -> "Checking…"
                count == 0 -> "All clear"
                count == 1 -> "1 thing to sort out"
                else -> "$count things to sort out"
            },
        )

        if (!state.online) {
            Notice(
                colors = HarbourTheme.status.info,
                icon = HarbourIcons.CloudOff,
                title = "Offline: showing this phone's sessions only",
                body = "Connect to see everything, including items the phone and server disagree on.",
            )
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        state.error?.let { error ->
            Notice(
                colors = HarbourTheme.status.error,
                icon = HarbourIcons.Warning,
                title = error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            ChoiceButton("Try again", onClick = actions::retry)
        }

        if (!state.loading && count == 0 && state.error == null) {
            Notice(
                colors = HarbourTheme.status.taking,
                icon = HarbourIcons.Check,
                title = "Nothing needs attention",
                body = if (state.online) "Every session is closed and every item agrees." else null,
            )
        }

        state.entries.forEach { entry ->
            val busy = state.busyId == entry.id
            when (entry) {
                is AttentionEntry.ExpiredSession -> ExpiredSessionCard(entry, busy, actions)
                is AttentionEntry.Conflict -> ConflictCard(entry, busy, actions)
            }
        }

        SecondaryAction("Back", onClick = actions::back)
    }
}

@Composable
private fun EntryCard(content: @Composable () -> Unit) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun EntryTitle(title: String, subtitle: String) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800)),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExpiredSessionCard(entry: AttentionEntry.ExpiredSession, busy: Boolean, actions: AttentionActions) {
    EntryCard {
        EntryTitle("${entry.holderName}'s session ran out", "Before it was confirmed · ${whenText(entry.expiredAt)}")
        val warning = HarbourTheme.status.warning
        Surface(color = warning.container, contentColor = warning.content, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (entry.items.size == 1) "1 item is unverified" else "${entry.items.size} items are unverified",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(800)),
                )
                entry.items.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Text("What happened?", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(700)))
        ChoiceButton("${entry.holderName} took them", enabled = !busy) {
            actions.resolveSession(entry.id, SessionResolution.CONFIRMED)
        }
        ChoiceButton("They're still in the room", enabled = !busy) {
            actions.resolveSession(entry.id, SessionResolution.RESTORED)
        }
        ChoiceButton("They're missing", enabled = !busy, danger = true) {
            actions.resolveSession(entry.id, SessionResolution.MISSING)
        }
    }
}

@Composable
private fun ConflictCard(entry: AttentionEntry.Conflict, busy: Boolean, actions: AttentionActions) {
    EntryCard {
        EntryTitle("${entry.itemName} · ${entry.itemCode}", "This phone and the server disagree. The server's version is kept for now.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SideBox("This phone", entry.phone, Modifier.weight(1f))
            SideBox("Server", entry.server, Modifier.weight(1f))
        }
        ChoiceButton("Keep the server's", enabled = !busy) {
            actions.resolveConflict(entry.id, ConflictChoice.KEEP_SERVER)
        }
        ChoiceButton("Use this phone's", enabled = !busy) {
            actions.resolveConflict(entry.id, ConflictChoice.APPLY_PHONE)
        }
    }
}

@Composable
private fun SideBox(label: String, side: AttentionEntry.Side, modifier: Modifier = Modifier) {
    Surface(color = HarbourTheme.surfaces.low, shape = RoundedCornerShape(16.dp), modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(side.what, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(800)))
            Text(side.who, style = MaterialTheme.typography.bodySmall)
            Text(whenText(side.at), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChoiceButton(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primaryContainer
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}
