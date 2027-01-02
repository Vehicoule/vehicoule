package org.vehicoule.design

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import org.jetbrains.compose.resources.Font
import org.vehicoule.design.res.Res
import org.vehicoule.design.res.bricolage_grotesque
import org.vehicoule.design.res.google_sans_flex

/**
 * The official sizes, in our two fonts: Bricolage Grotesque for titles from 22 sp up. The official
 * spacing was made for another font: ours are drawn to stand closer.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun typography(): Typography {
    val text =
        FontFamily(
            listOf(FontWeight.Normal, Name, FontWeight.SemiBold, FontWeight.Bold).map {
                Font(Res.font.google_sans_flex, it)
            },
        )
    val large = title(FontWeight(780), opticalSize = 36f)
    val small = title(FontWeight.Bold, opticalSize = 22f)
    return remember(text, large, small) {
        fun TextStyle.text() =
            copy(
                fontFamily = text,
                fontWeight = if (fontWeight == FontWeight.Medium) Name else fontWeight,
                letterSpacing = 0.em,
            )
        fun TextStyle.large() =
            copy(
                fontFamily = large,
                fontWeight = FontWeight(780),
                letterSpacing = (-0.04).em,
                lineHeight = 1.05.em,
            )
        fun TextStyle.small() =
            copy(fontFamily = small, fontWeight = FontWeight.Bold, letterSpacing = (-0.03).em)
        with(Typography()) {
            copy(
                displayLarge = displayLarge.large(),
                displayMedium = displayMedium.large(),
                displaySmall = displaySmall.large(),
                headlineLarge = headlineLarge.large(),
                headlineMedium = headlineMedium.large(),
                headlineSmall = headlineSmall.small(),
                titleLarge = titleLarge.small(),
                titleMedium = titleMedium.text(),
                titleSmall = titleSmall.text(),
                bodyLarge = bodyLarge.text(),
                bodyMedium = bodyMedium.text(),
                bodySmall = bodySmall.text(),
                labelLarge = labelLarge.text(),
                labelMedium = labelMedium.text(),
                labelSmall = labelSmall.text(),
                displayLargeEmphasized = displayLargeEmphasized.large(),
                displayMediumEmphasized = displayMediumEmphasized.large(),
                displaySmallEmphasized = displaySmallEmphasized.large(),
                headlineLargeEmphasized = headlineLargeEmphasized.large(),
                headlineMediumEmphasized = headlineMediumEmphasized.large(),
                headlineSmallEmphasized = headlineSmallEmphasized.small(),
                titleLargeEmphasized = titleLargeEmphasized.small(),
                titleMediumEmphasized = titleMediumEmphasized.text(),
                titleSmallEmphasized = titleSmallEmphasized.text(),
                bodyLargeEmphasized = bodyLargeEmphasized.text().copy(fontWeight = Name),
                bodyMediumEmphasized = bodyMediumEmphasized.text(),
                bodySmallEmphasized = bodySmallEmphasized.text(),
                labelLargeEmphasized = labelLargeEmphasized.text(),
                labelMediumEmphasized = labelMediumEmphasized.text(),
                labelSmallEmphasized = labelSmallEmphasized.text(),
            )
        }
    }
}

/** Of what has a name: a track, a button. The official 500 is too close to the text around it. */
private val Name = FontWeight(570)

@Composable
private fun title(weight: FontWeight, opticalSize: Float): FontFamily =
    FontFamily(
        Font(
            Res.font.bricolage_grotesque,
            weight,
            variationSettings =
                FontVariation.Settings(
                    weight,
                    FontStyle.Normal,
                    FontVariation.Setting("opsz", opticalSize),
                ),
        ),
    )
