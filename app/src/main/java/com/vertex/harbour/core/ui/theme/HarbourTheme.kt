package com.vertex.harbour.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** One status kind: [color] for icons and text on surface, [container] + [content] for notices. */
@Immutable
data class StatusColors(val color: Color, val container: Color, val content: Color)

/** Sue's five status kinds (tokens.json), contrast-checked in light and dark. */
@Immutable
data class HarbourStatusColors(
    val taking: StatusColors,
    val returning: StatusColors,
    val warning: StatusColors,
    val error: StatusColors,
    val info: StatusColors,
)

val LocalHarbourStatusColors = staticCompositionLocalOf { lightStatus }

/**
 * Surface roles Material3 1.1 doesn't have yet (tokens.json): [card] for rows and panels on the
 * screen background, [track] for the timer ring and switches. Drop when the BOM is upgraded.
 */
@Immutable
data class HarbourSurfaces(val card: Color, val low: Color, val track: Color)

internal val lightSurfaces = HarbourSurfaces(card = Color(0xFFFFFFFF), low = Color(0xFFF1F4F5), track = Color(0xFFE6E9E9))
internal val darkSurfaces = HarbourSurfaces(card = Color(0xFF272B2B), low = Color(0xFF181C1D), track = Color(0xFF323536))

val LocalHarbourSurfaces = staticCompositionLocalOf { lightSurfaces }

/** Access: HarbourTheme.status.taking etc. */
object HarbourTheme {
    val status: HarbourStatusColors
        @Composable @ReadOnlyComposable get() = LocalHarbourStatusColors.current
    val surfaces: HarbourSurfaces
        @Composable @ReadOnlyComposable get() = LocalHarbourSurfaces.current
}

/** The brand stays fixed: no dynamic (wallpaper) colour (Sue, Phase 1 tokens). */
@Composable
fun HarbourTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalHarbourStatusColors provides if (darkTheme) darkStatus else lightStatus,
        LocalHarbourSurfaces provides if (darkTheme) darkSurfaces else lightSurfaces,
    ) {
        val scheme = if (darkTheme) darkScheme else lightScheme
        MaterialTheme(
            // Screens sit on the token surface, not M3's default background.
            colorScheme = scheme.copy(background = scheme.surface, onBackground = scheme.onSurface),
            typography = harbourTypography().withHarbourFont(),
            shapes = harbourShapes,
            content = content,
        )
    }
}
