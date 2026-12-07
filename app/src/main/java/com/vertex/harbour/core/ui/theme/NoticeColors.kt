package com.vertex.harbour.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Fixed notice colours from Sue's spec (2026-12-07). Every pair is at least 7:1 contrast. */
data class NoticeColors(val container: Color, val content: Color)

object HarbourNoticeColors {
    @Composable
    fun taking() = pick(
        light = NoticeColors(Color(0xFFD3F5DC), Color(0xFF0B5323)),
        dark = NoticeColors(Color(0xFF0F3D1E), Color(0xFFB6F0C6)),
    )

    @Composable
    fun returning() = pick(
        light = NoticeColors(Color(0xFFD6E6FF), Color(0xFF0A3D7A)),
        dark = NoticeColors(Color(0xFF0E2F5A), Color(0xFFC9DEFF)),
    )

    @Composable
    fun warning() = pick(
        light = NoticeColors(Color(0xFFFFE8B3), Color(0xFF5C3B00)),
        dark = NoticeColors(Color(0xFF4A3300), Color(0xFFFFDF9E)),
    )

    @Composable
    fun error() = pick(
        light = NoticeColors(Color(0xFFFFDAD6), Color(0xFF8C1D18)),
        dark = NoticeColors(Color(0xFF5C1410), Color(0xFFFFDAD6)),
    )

    /** Neutral, for instructions that are neither success nor failure. Not part of Sue's four. */
    @Composable
    fun info() = NoticeColors(
        MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.onSurfaceVariant,
    )

    @Composable
    private fun pick(light: NoticeColors, dark: NoticeColors) = if (isSystemInDarkTheme()) dark else light
}
