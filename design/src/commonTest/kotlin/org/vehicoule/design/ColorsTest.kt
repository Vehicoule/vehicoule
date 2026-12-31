package org.vehicoule.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertTrue

/** What the boards guarantee, in light and in dark. */
class ColorsTest {
    private class Pair(
        val name: String,
        val least: Double,
        val front: ColorScheme.() -> Color,
        val back: ColorScheme.() -> Color,
    )

    private val pairs =
        listOf(
            Pair("text on the page", 7.0, { onSurface }, { surface }),
            Pair("text on a quiet button", 7.0, { onSurface }, { surfaceContainer }),
            Pair("text on the mini player", 7.0, { onSurface }, { surfaceContainerHighest }),
            Pair("second text on the page", 7.0, { onSurfaceVariant }, { surface }),
            Pair("second text on a block", 4.5, { onSurfaceVariant }, { surfaceContainer }),
            Pair(
                "second text on the mini player",
                4.5,
                { onSurfaceVariant },
                { surfaceContainerHighest },
            ),
            Pair("second text of a menu", 4.5, { onSurfaceVariant }, { surfaceContainerLow }),
            Pair("text on the main button", 7.0, { onPrimary }, { primary }),
            Pair("text on what is chosen", 7.0, { onSecondaryContainer }, { secondaryContainer }),
            Pair("chosen in a menu", 7.0, { onTertiaryContainer }, { tertiaryContainer }),
            Pair("message at the bottom", 7.0, { inverseOnSurface }, { inverseSurface }),
            Pair("track, switch off", 3.0, { outline }, { surface }),
        )

    @Test
    fun `every pair can be read`() {
        for ((mode, colors) in listOf("light" to LightColors, "dark" to DarkColors)) {
            for (pair in pairs) {
                val lights = listOf(pair.front(colors), pair.back(colors)).map { it.luminance() }
                val ratio = (lights.max() + 0.05) / (lights.min() + 0.05)
                assertTrue(ratio >= pair.least, "$mode, ${pair.name}: $ratio")
            }
        }
    }

    @Test
    fun `colour only comes from images`() {
        for (colors in listOf(LightColors, DarkColors)) {
            for (color in
                with(colors) {
                    listOf(
                        primary,
                        secondaryContainer,
                        tertiary,
                        error,
                        errorContainer,
                        outline,
                        surfaceContainer,
                        surfaceVariant,
                    )
                }) {
                assertTrue(color.red == color.green && color.green == color.blue, "$color")
            }
        }
    }
}
