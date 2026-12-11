package com.vertex.harbour.core.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.vertex.harbour.R

/**
 * Atkinson Hyperlegible Next (SIL OFL 1.1, licence in Docs/design/fonts), one variable font file.
 * Chosen for legibility at a shared stand: distinct I/l/1 and O/0, which matters for INV codes.
 */
@OptIn(ExperimentalTextApi::class)
private fun weight(w: Int) = Font(
    resId = R.font.atkinson_hyperlegible_next,
    weight = FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w)),
)

val HarbourFontFamily = FontFamily(weight(400), weight(600), weight(700), weight(800))

private fun TextStyle.harbour() = copy(fontFamily = HarbourFontFamily)

/** Applies the Harbour font to every style of [base], keeping its sizes and weights. */
internal fun Typography.withHarbourFont() = copy(
    displayLarge = displayLarge.harbour(),
    displayMedium = displayMedium.harbour(),
    displaySmall = displaySmall.harbour(),
    headlineLarge = headlineLarge.harbour(),
    headlineMedium = headlineMedium.harbour(),
    headlineSmall = headlineSmall.harbour(),
    titleLarge = titleLarge.harbour(),
    titleMedium = titleMedium.harbour(),
    titleSmall = titleSmall.harbour(),
    bodyLarge = bodyLarge.harbour(),
    bodyMedium = bodyMedium.harbour(),
    bodySmall = bodySmall.harbour(),
    labelLarge = labelLarge.harbour(),
    labelMedium = labelMedium.harbour(),
    labelSmall = labelSmall.harbour(),
)
