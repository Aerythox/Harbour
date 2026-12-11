package com.vertex.harbour.core.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vertex.harbour.core.ui.theme.HarbourTheme
import com.vertex.harbour.core.ui.theme.StatusColors

/*
 * Shared building blocks for the v2 screens (canvas "Harbour redesign: phone screens").
 * Screens use these instead of styling things ad hoc: one definition per notice, row, chip and button.
 */

/** Which list a session line belongs to. */
enum class LineKind { Taking, Returning }

@Composable
private fun LineKind.colors(): StatusColors =
    if (this == LineKind.Taking) HarbourTheme.status.taking else HarbourTheme.status.returning

/** Screen title with a smaller line under it, and an optional slot on the right (timer ring). */
@Composable
fun ScreenHeader(title: String, subtitle: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight(800)),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

/** Session countdown: a ring that empties, with the time left in the middle. [progress] is 0..1 left. */
@Composable
fun TimerRing(timeLeft: String, progress: Float, modifier: Modifier = Modifier, size: Dp = 60.dp) {
    val track = HarbourTheme.surfaces.track
    val fill = MaterialTheme.colorScheme.primaryContainer
    Box(
        modifier.size(size).semantics { contentDescription = "$timeLeft left in this session" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 7.dp.toPx()
            drawArc(track, 0f, 360f, false, style = Stroke(w))
            drawArc(fill, -90f, 360f * progress.coerceIn(0f, 1f), false, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text(timeLeft, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** A small rounded label: counts, "Synced 3 min ago", "Admin · 9 min left". */
@Composable
fun StatusChip(text: String, colors: StatusColors, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Surface(color = colors.container, contentColor = colors.content, shape = RoundedCornerShape(16.dp), modifier = modifier) {
        Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** "Taking · 2" / "Returning · 1" above a list. */
@Composable
fun SectionLabel(kind: LineKind, count: Int, modifier: Modifier = Modifier, suffix: String = "") {
    val label = if (kind == LineKind.Taking) "Taking" else "Returning"
    Text(
        "$label · $count$suffix",
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight(800)),
        color = kind.colors().color,
        modifier = modifier.padding(top = 4.dp).semantics { heading() },
    )
}

/**
 * One item in a session list: a colour bar for taking/returning, the name, the INV code and an
 * optional note ("Held by Robin T." in a warning tag). [onRemove] null hides the remove button.
 */
@Composable
fun ItemRow(
    name: String,
    code: String,
    kind: LineKind,
    modifier: Modifier = Modifier,
    heldNote: String? = null,
    onRemove: (() -> Unit)? = null,
) {
    Surface(color = HarbourTheme.surfaces.card, shape = RoundedCornerShape(16.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(5.dp).fillMaxHeight().heightIn(min = 60.dp)
                    .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                    .background(kind.colors().color),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 6.dp, bottom = 6.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(700)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(code, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (heldNote != null) {
                        val w = HarbourTheme.status.warning
                        Text(
                            heldNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = w.content,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(w.container).padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            if (onRemove != null) {
                IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
                    Icon(HarbourIcons.Close, contentDescription = "Remove $name", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The one tinted notice style: icon, bold title, optional body. Offline, warnings, conflicts. */
@Composable
fun Notice(colors: StatusColors, icon: ImageVector, title: String, modifier: Modifier = Modifier, body: String? = null) {
    Surface(color = colors.container, contentColor = colors.content, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(24.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight(800)))
                if (body != null) Text(body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The main action of a screen: full width, 60 dp, pill. */
@Composable
fun PrimaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().height(60.dp),
        shape = RoundedCornerShape(30.dp),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = Color.White),
    ) { Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight(800))) }
}

/** A quiet text action under the main one: Cancel, Back to scanning, Sign out. */
@Composable
fun SecondaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primaryContainer)
    }
}

/** The orange "tap your ID" panel (Review): the one thing that saves stands out. */
@Composable
fun TapPanel(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary, shape = RoundedCornerShape(32.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
            Icon(HarbourIcons.Nfc, null, Modifier.size(76.dp))
            Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight(800)), textAlign = TextAlign.Center)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiaryContainer, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Big orange tap target (Idle). When [active], soft rings pulse outward; when not (NFC off or
 * missing), the target turns grey and stays still, so it never invites a tap that can't work.
 */
@Composable
fun NfcTarget(modifier: Modifier = Modifier, size: Dp = 208.dp, active: Boolean = true) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val ring = MaterialTheme.colorScheme.onPrimaryContainer
        if (active) {
            val pulse by rememberInfiniteTransition(label = "nfc").animateFloat(
                0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "ring",
            )
            Canvas(Modifier.fillMaxSize()) {
                val r = this.size.minDimension / 2
                repeat(2) { i ->
                    val p = (pulse + i / 2f) % 1f
                    drawCircle(ring.copy(alpha = (1f - p) * 0.4f), radius = r * (0.79f + 0.21f * p), style = Stroke(2.dp.toPx()))
                }
            }
        } else {
            Canvas(Modifier.fillMaxSize()) { drawCircle(ring.copy(alpha = 0.25f), style = Stroke(2.dp.toPx())) }
        }
        Surface(
            shape = CircleShape,
            color = if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline,
            contentColor = MaterialTheme.colorScheme.onTertiary,
            modifier = Modifier.size(size * 0.79f),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(HarbourIcons.Nfc, null, Modifier.size(size * 0.4f)) }
        }
    }
}

/** "Next person: tap your ID · Back to the start in 5 s" bar on result screens. */
@Composable
fun NextTapBar(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = Color.White, shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(HarbourIcons.Nfc, null, Modifier.size(36.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight(800)))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

/**
 * The centred layout of Confirmed, First run and Card not active: a big rounded icon tile, a
 * headline, a sentence, optional extra content, then [bottom] (actions or the next-tap bar).
 */
@Composable
fun ResultLayout(
    icon: ImageVector,
    tile: StatusColors,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.primary,
    extra: @Composable () -> Unit = {},
    bottom: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            Surface(shape = RoundedCornerShape(44.dp), color = tile.container, contentColor = tile.content, modifier = Modifier.size(148.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(76.dp)) }
            }
            Text(
                title,
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight(800), fontSize = 34.sp, lineHeight = 38.sp),
                color = titleColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            extra()
        }
        bottom()
    }
}

/** Equal-width cells in a row: idle steps, admin counts. */
@Composable
fun EqualRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/**
 * The plain page of admin and setup screens: surface background, scrolls, 20 dp sides, content
 * capped at 560 dp and centred on wide screens.
 */
@Composable
fun PageColumn(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
        }
    }
}
