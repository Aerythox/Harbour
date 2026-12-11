package com.vertex.harbour.feature.people

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.components.StatusChip
import com.vertex.harbour.core.ui.theme.HarbourTheme

private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

/**
 * Admin "People": find someone, then two switches: Admin and Active. Nothing else on purpose
 * (Harbour is a subsystem; cards and names come from the company list).
 */
@Composable
fun PeopleScreen(state: PeopleState, actions: PeopleActions) {
    BackHandler { actions.back() }

    state.confirm?.let { pending ->
        AlertDialog(
            onDismissRequest = actions::dismissDeactivate,
            title = { Text("Switch off ${pending.displayName}?") },
            text = {
                Text(
                    "${pending.displayName} still has ${items(pending.holdsItems)} under their name. " +
                            "Those stay with them until they're returned or sorted out in Needs attention. " +
                            "Their card stops working in Harbour.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = actions::confirmDeactivate,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Switch off") }
            },
            dismissButton = { TextButton(onClick = actions::dismissDeactivate) { Text("Keep active") } },
        )
    }

    PageColumn {
        ScreenHeader("People", "Admin role and access")

        OutlinedTextField(
            value = state.query,
            onValueChange = actions::queryChange,
            label = { Text(if (state.online) "Search by name" else "Search by short name") },
            leadingIcon = { Icon(HarbourIcons.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth(),
        )
        if (!state.online) {
            Notice(
                colors = HarbourTheme.status.info,
                icon = HarbourIcons.CloudOff,
                title = "Connect to search by full name",
                body = "Offline, you can still change roles and access. Changes are sent when the phone connects.",
            )
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let {
            Notice(
                colors = HarbourTheme.status.error,
                icon = HarbourIcons.Warning,
                title = it,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (!state.loading && state.people.isEmpty()) {
            Text(
                if (state.query.isBlank()) "No people to show yet." else "No one matches \"${state.query.trim()}\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        state.people.forEach { person -> PersonCard(person, busy = state.busyId == person.id, actions) }

        SecondaryAction("Back", onClick = actions::back)
    }
}

@Composable
private fun PersonCard(person: PersonRow, busy: Boolean, actions: PeopleActions) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        person.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val detail = listOfNotNull(person.fullName, person.department).joinToString(" · ")
                    if (detail.isNotEmpty()) {
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (person.holdsItems > 0) StatusChip("Holds ${items(person.holdsItems)}", HarbourTheme.status.warning)
            }
            Divider(Modifier.padding(vertical = 8.dp))
            val lockedAdmin = person.isLastAdmin
            SwitchRow(
                label = "Admin",
                note = if (lockedAdmin) "The only admin. Make someone else admin first." else null,
                checked = person.role == UserRole.Admin,
                enabled = !busy && !lockedAdmin,
            ) { on -> actions.setRole(person.id, if (on) UserRole.Admin else UserRole.Regular) }
            SwitchRow(
                label = "Can use Harbour",
                note = if (!person.active) "Switched off: their card won't sign in." else null,
                checked = person.active,
                enabled = !busy && !lockedAdmin,
            ) { on -> actions.setActive(person.id, on) }
        }
    }
}

/** The whole row toggles (48 dp+), not just the small switch. */
@Composable
private fun SwitchRow(label: String, note: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
