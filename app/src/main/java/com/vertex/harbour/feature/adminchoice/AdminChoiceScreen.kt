package com.vertex.harbour.feature.adminchoice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.core.ui.components.EqualRow
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.core.ui.theme.StatusColors
import kotlinx.coroutines.flow.Flow

/** Admin screens go back to idle after this long without a touch (Sue's spec). */
const val ADMIN_IDLE_TIMEOUT_MILLIS = 60_000L

/**
 * The admin's home after an admin card tap. Minimal on purpose (Harbour is a subsystem):
 * start a session, register, export, and when wired, Needs attention and People.
 *
 * Card taps are ignored here and on every admin screen (user, 2026-12-10).
 * @param needsAttentionCount items waiting for an admin; null or 0 hides the button.
 * @param onNeedsAttention null until the Needs attention screen is wired.
 * @param onPeople null until the People screen is wired.
 * @param onRemoveItem null until the Remove an item screen is wired.
 * @param onConnect null until the Connection screen is wired.
 */
@Composable
fun AdminChoiceScreen(
    user: User,
    onStartSession: () -> Unit,
    onRegisterItems: () -> Unit,
    onExportData: () -> Unit,
    onCancel: () -> Unit,
    needsAttentionCount: Int? = null,
    onNeedsAttention: (() -> Unit)? = null,
    onPeople: (() -> Unit)? = null,
    onRemoveItem: (() -> Unit)? = null,
    onConnect: (() -> Unit)? = null,
) {
    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onCancel) {
        PageColumn {
            ScreenHeader(title = "Hi, ${user.greetingName}", subtitle = "Admin")

            val count = needsAttentionCount ?: 0
            if (onNeedsAttention != null && count > 0) {
                AttentionButton(count, onNeedsAttention)
            }

            PrimaryAction("Start a session", onClick = onStartSession)

            EqualRow {
                ActionTile("Register items", HarbourIcons.Add, onRegisterItems, Modifier.weight(1f))
                ActionTile("Export data", HarbourIcons.Download, onExportData, Modifier.weight(1f))
            }
            if (onRemoveItem != null) {
                ActionTile(
                    "Remove an item",
                    HarbourIcons.Close,
                    onRemoveItem,
                    Modifier.fillMaxWidth(),
                    subtitle = "Lost, broken or no longer used. You can restore it later.",
                )
            }
            if (onPeople != null) {
                ActionTile(
                    "People",
                    HarbourIcons.Search,
                    onPeople,
                    Modifier.fillMaxWidth(),
                    subtitle = "Admin role and access",
                )
            }

            if (onConnect != null) {
                ActionTile(
                    "Connection",
                    HarbourIcons.Sync,
                    onConnect,
                    Modifier.fillMaxWidth(),
                    subtitle = "Link this phone to Harbour's database",
                )
            }

            SecondaryAction("Sign out", onClick = onCancel)
        }
    }
}

/** Warning-tinted, only when something is waiting: "Review 1 item that needs attention". */
@Composable
private fun AttentionButton(count: Int, onClick: () -> Unit) {
    val colors: StatusColors = HarbourTheme.status.warning
    val text = if (count == 1) "Review 1 item that needs attention" else "Review $count items that need attention"
    Surface(
        color = colors.container,
        contentColor = colors.content,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(HarbourIcons.Warning, null, Modifier.size(24.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight(800)), modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ActionTile(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    Surface(
        color = HarbourTheme.surfaces.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(
            Modifier.heightIn(min = 96.dp).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primaryContainer)
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight(800)))
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
