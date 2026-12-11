package com.vertex.harbour.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Line icons from the v2 mockups (24 dp grid, round caps), so the app matches the canvas exactly.
 * Drawn in black and tinted by Icon(), like Material icons.
 */
object HarbourIcons {
    private fun line(name: String, strokeWidth: Float = 2f, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        paths.forEach {
            b.addPath(
                pathData = addPathNodes(it),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    /** NFC waves: the "tap your ID" sign. */
    val Nfc = line(
        "Nfc", 1.8f,
        "M5 10a2.5 2.5 0 0 1 0 4", "M8.5 7.5a6 6 0 0 1 0 9", "M12 5a10 10 0 0 1 0 14", "M15.5 2.5a14 14 0 0 1 0 19",
    )
    val Check = line("Check", 2.4f, "M5 12.5l4.5 4.5L19 7.5")
    val Close = line("Close", 2f, "M6 6l12 12M18 6L6 18")
    val Warning = line("Warning", 2f, "M12 3l9.5 17h-19z", "M12 10v4", "M12 17.5v.5")
    val CloudOff = line(
        "CloudOff", 2f,
        "M3 3l18 18", "M9.5 6.2A6 6 0 0 1 17.7 10H18a4 4 0 0 1 2.4 7.2M17 19H7a5 5 0 0 1-1.6-9.7",
    )
    val Sync = line(
        "Sync", 2f,
        "M4 12a8 8 0 0 1 13.7-5.7L20 8.6", "M20 4v4.6h-4.6", "M20 12a8 8 0 0 1-13.7 5.7L4 15.4", "M4 20v-4.6h4.6",
    )
    val Clock = line("Clock", 2f, "M12 3.5a8.5 8.5 0 1 1 0 17a8.5 8.5 0 1 1 0-17z", "M12 7.5V12l3 2")
    val CardOff = line("CardOff", 1.8f, "M5.5 6h13a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1-2.5 2.5h-13A2.5 2.5 0 0 1 3 15.5v-7A2.5 2.5 0 0 1 5.5 6z", "M7 14h4", "M15 10l3 3m0-3l-3 3")
    val Scan = line("Scan", 2f, "M4 7V5a1 1 0 0 1 1-1h2M17 4h2a1 1 0 0 1 1 1v2M20 17v2a1 1 0 0 1-1 1h-2M7 20H5a1 1 0 0 1-1-1v-2M7 12h10")
    val Add = line("Add", 2f, "M12 5v14M5 12h14")
    val Download = line("Download", 2f, "M12 4v11M7 10l5 5 5-5M5 20h14")
    val Back = line("Back", 2f, "M15 5l-7 7 7 7")
    val Search = line("Search", 2f, "M11 4.5a6.5 6.5 0 1 1 0 13a6.5 6.5 0 1 1 0-13z", "M16 16l4 4")
}
