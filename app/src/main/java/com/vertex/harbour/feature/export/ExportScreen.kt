package com.vertex.harbour.feature.export

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vertex.harbour.core.data.ExportResult
import com.vertex.harbour.core.data.ItemSummary
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.ui.IdleTimeout
import com.vertex.harbour.core.ui.components.HarbourIcons
import com.vertex.harbour.core.ui.components.Notice
import com.vertex.harbour.core.ui.components.PageColumn
import com.vertex.harbour.core.ui.components.PrimaryAction
import com.vertex.harbour.core.ui.components.ScreenHeader
import com.vertex.harbour.core.ui.components.SecondaryAction
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.feature.adminchoice.ADMIN_IDLE_TIMEOUT_MILLIS
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId

/**
 * @param onBack back to the admin choice screen ("Done").
 * @param onTimeout no touch for a minute: back to idle.
 */
@Composable
fun ExportScreen(
    controller: ExportController,
    onBack: () -> Unit,
    onTimeout: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(controller) { controller.shares.collect { shareExport(context, it) } }

    IdleTimeout(timeoutMillis = ADMIN_IDLE_TIMEOUT_MILLIS, onTimeout = onTimeout, activity = state) {
        PageColumn {
            ScreenHeader("Export data", "A copy of Harbour's data, shared from this phone")
            state.summary?.let { SummaryCard(it) }

            Text(
                "Includes",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight(800)),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            FileRow("Database copy", "Everything, for backup or a later move to a server")
            FileRow("Items and holders (CSV)", "Opens in Excel or Google Sheets")

            Notice(
                colors = HarbourTheme.status.warning,
                icon = HarbourIcons.Warning,
                title = "Includes people's names and what they hold",
                body = "Share only with people who should see it.",
            )
            if (state.loaded) {
                val now = remember(state.lastExportAt) { Instant.now() }
                Text(
                    lastExportText(state.lastExportAt, now, ZoneId.systemDefault()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.error?.let {
                Notice(
                    colors = HarbourTheme.status.error,
                    icon = HarbourIcons.Warning,
                    title = it,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            PrimaryAction(
                text = if (state.preparing) "Preparing export…" else "Share export",
                onClick = controller::export,
                enabled = !state.preparing,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            // Always shown: Harbour can't tell sharing from backing out of the share sheet.
            Text(
                "Save or send both files somewhere off this phone. Until then they aren't a backup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            SecondaryAction("Done", onClick = onBack)
        }
    }
}

@Composable
private fun SummaryCard(summary: ItemSummary) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            summaryText(summary),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight(700)),
            modifier = Modifier.padding(18.dp),
        )
    }
}

@Composable
private fun FileRow(title: String, body: String) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(HarbourIcons.Download, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primaryContainer)
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(700)))
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * "No items registered yet." or "12 items registered: 3 held, 1 unverified, 0 missing" (Sue's copy).
 * Zero counts stay visible: "0 missing" reassures an admin about to export.
 */
fun summaryText(summary: ItemSummary): String {
    if (summary.total == 0) return "No items registered yet."
    val items = if (summary.total == 1) "1 item registered" else "${summary.total} items registered"
    return "$items: ${summary.held} held, ${summary.unverified} unverified, ${summary.missing} missing"
}

/** Authority of the FileProvider declared in the manifest for cacheDir/exports. */
private fun exportAuthority(context: Context) = "${context.packageName}.exports"

private fun shareExport(context: Context, result: ExportResult) {
    val authority = exportAuthority(context)
    val uris = arrayListOf<Uri>(
        FileProvider.getUriForFile(context, authority, result.databaseFile),
        FileProvider.getUriForFile(context, authority, result.csvFile),
    )
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        putExtra(Intent.EXTRA_SUBJECT, "Harbour export")
        // ClipData carries the read grant through the chooser to the app the admin picks.
        clipData = ClipData.newRawUri(null, uris[0]).apply { addItem(ClipData.Item(uris[1])) }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(send, "Share export"))
    } catch (_: ActivityNotFoundException) {
        // No app can receive files. Nothing to undo: the files stay in private cache.
    }
}
