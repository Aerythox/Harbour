package com.vertex.harbour.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

enum class WindowWidth { Compact, Medium, Expanded }

/** Material breakpoints: under 600dp, 600-839dp, 840dp and up. Follows resizes and folds. */
@Composable
fun currentWindowWidth(): WindowWidth {
    val widthDp = LocalConfiguration.current.screenWidthDp
    return when {
        widthDp < 600 -> WindowWidth.Compact
        widthDp < 840 -> WindowWidth.Medium
        else -> WindowWidth.Expanded
    }
}