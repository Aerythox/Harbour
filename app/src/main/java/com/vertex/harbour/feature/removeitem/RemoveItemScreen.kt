package com.vertex.harbour.feature.removeitem

import androidx.activity.compose.BackHandler
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy")

private fun dateText(millis: Long): String =
    DATE_FORMAT.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun RemoveReason.label() = when (this) {
    RemoveReason.LOST -> "Lost"
    RemoveReason.BROKEN -> "Broken"
    RemoveReason.RETIRED -> "No longer used"
    RemoveReason.OTHER -> "Other"
}

/**
 * Admin "Remove an item" (and restore). Pick the item from the list, then one decision. Removing
 * never deletes: the item leaves scans and lists, its code is never reused, exports keep it.
 */
@Composable
fun RemoveItemScreen(state: RemoveItemState, actions: RemoveItemActions) {
    BackHandler { if (state is RemoveItemState.ItemList) actions.back() else actions.scanAnother() }

    if (state is RemoveItemState.ItemList) {
        ItemListStep(state, actions)
        return
    }
    PageColumn {
        ScreenHeader(title = "Remove an item", subtitle = null)
        when (state) {
            is RemoveItemState.ItemList -> Unit
            is RemoveItemState.Confirm -> ConfirmStep(state, actions)
            is RemoveItemState.Blocked -> BlockedStep(state, actions)
            is RemoveItemState.AlreadyRemoved -> AlreadyRemovedStep(state, actions)
            is RemoveItemState.Removed -> DoneStep("${state.code} removed", "It no longer shows up in scans or lists.")
            is RemoveItemState.Restored -> DoneStep("${state.code} restored", "It can be scanned again.")
            is RemoveItemState.NotFound -> {
                Notice(
                    colors = HarbourTheme.status.error,
                    icon = HarbourIcons.Warning,
                    title = "${state.code} isn't there any more",
                    body = "It may have just changed on another phone. Pick it again from the list.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                PrimaryAction("Back to the list", onClick = actions::scanAnother)
            }
        }
        SecondaryAction("Back", onClick = actions::back)
    }
}

/** Search on top, kept items, then a "Removed" section so restore stays reachable. Lazy: can be hundreds. */
@Composable
private fun ItemListStep(state: RemoveItemState.ItemList, actions: RemoveItemActions) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { Box(Modifier.widthIn(max = 560.dp)) { ScreenHeader("Remove an item", "Pick the item to remove or restore") } }
            item {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = actions::queryChange,
                    label = { Text("Search by name or code") },
                    leadingIcon = { Icon(HarbourIcons.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                )
            }
            if (state.loading) item { LinearProgressIndicator(Modifier.widthIn(max = 560.dp).fillMaxWidth()) }
            state.error?.let { item { Box(Modifier.widthIn(max = 560.dp)) { ErrorNotice(it) } } }
            if (!state.loading && state.items.isEmpty() && state.removedItems.isEmpty() && state.error == null) {
                item {
                    Text(
                        if (state.query.isBlank()) "No items registered yet." else "No item matches \"${state.query.trim()}\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                    )
                }
            }
            items(state.items, key = { "k-" + it.code }) { row ->
                ListRow(row, Modifier.widthIn(max = 560.dp)) { actions.pick(row.code) }
            }
            if (state.removedItems.isNotEmpty()) {
                item {
                    Text(
                        "Removed · ${state.removedItems.size}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight(800)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(top = 8.dp).semantics { heading() },
                    )
                }
                items(state.removedItems, key = { "r-" + it.code }) { row ->
                    ListRow(row, Modifier.widthIn(max = 560.dp)) { actions.pick(row.code) }
                }
            }
            item { Box(Modifier.widthIn(max = 560.dp)) { SecondaryAction("Back", onClick = actions::back) } }
        }
    }
}

/** One item: name, code and status. Removed or blocked items read quieter but stay tappable (they explain why). */
@Composable
private fun ListRow(row: RemoveListItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val quiet = row.removed || row.statusText != "Available"
    Surface(
        color = if (row.removed) HarbourTheme.surfaces.low else HarbourTheme.surfaces.card,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClickLabel = if (row.removed) "Restore" else "Remove", onClick = onClick),
    ) {
        Row(
            Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    row.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight(700)),
                    color = if (quiet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    row.code,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(row.statusText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ItemCard(name: String, code: String, detail: String?) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight(800)))
            Text(
                code,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(700)),
                color = MaterialTheme.colorScheme.primary,
            )
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ConfirmStep(state: RemoveItemState.Confirm, actions: RemoveItemActions) {
    ItemCard(state.name, state.code, state.status)
    Text(
        "Removing hides it from scans and lists. ${state.code} is never given to another item, " +
                "exports still include it, and you can restore it later.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "Why is it being removed?",
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight(800)),
    )
    Column(Modifier.selectableGroup()) {
        RemoveReason.entries.forEach { reason ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .selectable(
                        selected = state.reason == reason,
                        enabled = !state.busy,
                        role = Role.RadioButton,
                        onClick = { actions.pickReason(reason) },
                    )
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = state.reason == reason, onClick = null, enabled = !state.busy)
                Text(reason.label(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    if (state.reason != null) {
        val required = state.reason == RemoveReason.OTHER
        OutlinedTextField(
            value = state.note,
            onValueChange = actions::noteChange,
            label = { Text(if (required) "What happened?" else "Note (optional)") },
            supportingText = { Text("${state.note.length} / ${RemoveItemState.NOTE_MAX}") },
            enabled = !state.busy,
            maxLines = 3,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    state.error?.let { ErrorNotice(it) }
    Button(
        onClick = actions::remove,
        enabled = state.canRemove,
        shape = RoundedCornerShape(30.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
    ) {
        Text(
            if (state.busy) "Removing…" else "Remove",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight(800)),
        )
    }
    SecondaryAction("Cancel", onClick = actions::scanAnother)
}

@Composable
private fun BlockedStep(state: RemoveItemState.Blocked, actions: RemoveItemActions) {
    ItemCard(state.name, state.code, null)
    val body = when (val why = state.why) {
        is BlockReason.HeldBy -> "Held by ${why.displayName}. It has to be returned first."
        BlockReason.BeingReturned -> "A return is waiting to be confirmed. Sort it out in Needs attention first."
        BlockReason.InOpenSession -> "It's in a session that's still open. Try again when that session ends."
    }
    Notice(
        colors = HarbourTheme.status.info,
        icon = HarbourIcons.Clock,
        title = "Can't remove this item yet",
        body = body,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    PrimaryAction("Back to the list", onClick = actions::scanAnother)
}

@Composable
private fun AlreadyRemovedStep(state: RemoveItemState.AlreadyRemoved, actions: RemoveItemActions) {
    ItemCard(state.name, state.code, null)
    val reason = state.reason.label() + (state.note?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
    Notice(
        colors = HarbourTheme.status.warning,
        icon = HarbourIcons.Warning,
        title = "Removed ${dateText(state.removedAt)}",
        body = reason,
    )
    state.error?.let { ErrorNotice(it) }
    PrimaryAction(
        text = if (state.busy) "Restoring…" else "Restore item",
        onClick = actions::restore,
        enabled = !state.busy,
    )
    SecondaryAction("Cancel", onClick = actions::scanAnother)
}

/** Removed / Restored: the controller goes back to scanning after AUTO_RESET_MS; show the countdown. */
@Composable
private fun DoneStep(title: String, body: String) {
    val total = (RemoveItemState.AUTO_RESET_MS / 1000).toInt()
    var left by remember(title) { mutableIntStateOf(total) }
    LaunchedEffect(title) {
        while (left > 0) {
            delay(1_000)
            left--
        }
    }
    Notice(
        colors = HarbourTheme.status.taking,
        icon = HarbourIcons.Check,
        title = title,
        body = "$body Back to the list in $left s.",
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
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
