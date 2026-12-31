package org.vehicoule.app.catalog

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.like
import org.vehicoule.app.res.sample_main
import org.vehicoule.design.Quiet
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.allDrawableResources
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on

internal fun LazyListScope.colors() {
    sample("surface, surfaceContainer, surfaceContainerHighest, surfaceContainerLow") {
        with(MaterialTheme.colorScheme) {
            Side {
                Swatch("surface", surface, onSurface, onSurfaceVariant)
                Swatch("surfaceContainer", surfaceContainer, onSurface, onSurfaceVariant)
                Swatch(
                    "surfaceContainerHighest",
                    surfaceContainerHighest,
                    onSurface,
                    onSurfaceVariant,
                )
                Swatch("surfaceContainerLow", surfaceContainerLow, onSurface, onSurfaceVariant)
            }
        }
    }
    sample("primary, secondaryContainer") {
        with(MaterialTheme.colorScheme) {
            Side {
                Swatch("primary", primary, onPrimary, outlineVariant)
                Swatch(
                    "secondaryContainer",
                    secondaryContainer,
                    onSecondaryContainer,
                    outlineVariant,
                )
            }
        }
    }
    sample("outline, outlineVariant") {
        with(MaterialTheme.colorScheme) {
            Side {
                Swatch("outline", outline, surface, surface)
                Swatch("outlineVariant", outlineVariant, onSurface, onSurface)
            }
        }
    }
}

@Composable
private fun Swatch(name: String, back: Color, front: Color, second: Color) =
    Surface(
        Modifier.size(200.dp, 88.dp),
        MaterialTheme.shapes.large,
        back,
        border = ButtonDefaults.outlinedButtonBorder(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("Aa", color = front, style = MaterialTheme.typography.titleLarge)
            Text(name, color = second, style = MaterialTheme.typography.labelMedium)
        }
    }

internal fun LazyListScope.texts() {
    val styles =
        listOf<Pair<String, @Composable () -> TextStyle>>(
            "displaySmall" to { MaterialTheme.typography.displaySmall },
            "headlineMedium" to { MaterialTheme.typography.headlineMedium },
            "headlineSmall" to { MaterialTheme.typography.headlineSmall },
            "titleLarge" to { MaterialTheme.typography.titleLarge },
            "titleMedium" to { MaterialTheme.typography.titleMedium },
            "bodyLarge" to { MaterialTheme.typography.bodyLarge },
            "bodyMedium" to { MaterialTheme.typography.bodyMedium },
            "labelLarge" to { MaterialTheme.typography.labelLarge },
            "labelMedium" to { MaterialTheme.typography.labelMedium },
        )
    for ((name, style) in styles) sample(name) {
        Text("Où tu vas, 帰り道, Vol. 1", style = style())
    }
}

internal fun LazyListScope.icons() =
    sample("Material Symbols Rounded") {
        Side {
            for (icon in Design.allDrawableResources.values) Icon(painterResource(icon), null)
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.buttons() {
    sample("Button") {
        Side {
            Button({}, ButtonDefaults.shapes()) { Text(stringResource(Res.string.sample_main)) }
            Button({}, ButtonDefaults.shapes()) {
                Icon(
                    painterResource(Design.drawable.add),
                    null,
                    Modifier.padding(end = ButtonDefaults.IconSpacing)
                        .size(ButtonDefaults.IconSize),
                )
                Text(stringResource(Res.string.sample_main))
            }
            Button({}, ButtonDefaults.shapes(), enabled = false) {
                Text(stringResource(Res.string.sample_main))
            }
        }
    }
    sample("FilledTonalButton") {
        FilledTonalButton({}, ButtonDefaults.shapes(), colors = Quiet.button) {
            Text(stringResource(Res.string.sample_main))
        }
    }
    sample("OutlinedButton") {
        OutlinedButton({}, ButtonDefaults.shapes()) {
            Text(stringResource(Res.string.sample_main))
        }
    }
    sample("TextButton") {
        TextButton({}, ButtonDefaults.shapes()) { Text(stringResource(Res.string.sample_main)) }
    }
    sample("Button: XS, S, M, L") {
        Side {
            for (height in
                listOf(
                    ButtonDefaults.ExtraSmallContainerHeight,
                    ButtonDefaults.MinHeight,
                    ButtonDefaults.MediumContainerHeight,
                    ButtonDefaults.LargeContainerHeight,
                )) {
                Button(
                    {},
                    ButtonDefaults.shapesFor(height),
                    Modifier.heightIn(height),
                    contentPadding = ButtonDefaults.contentPaddingFor(height),
                ) {
                    Text(
                        stringResource(Res.string.sample_main),
                        style = ButtonDefaults.textStyleFor(height),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.iconButtons() {
    sample("IconButton, FilledIconButton, FilledTonalIconButton, OutlinedIconButton") {
        val shapes = IconButtonDefaults.shapes()
        Side {
            IconButton({}, shapes) { Glyph(Design.drawable.add) }
            FilledIconButton({}, shapes) { Glyph(Design.drawable.add) }
            FilledTonalIconButton({}, shapes, colors = Quiet.icon) { Glyph(Design.drawable.add) }
            OutlinedIconButton({}, shapes) { Glyph(Design.drawable.add) }
        }
    }
    sample("IconToggleButton, FilledIconToggleButton") {
        var on by rememberSaveable { mutableStateOf(true) }
        val icon = if (on) Design.drawable.heart_on else Design.drawable.heart
        Side {
            IconToggleButton(on, { on = it }, IconButtonDefaults.toggleableShapes()) {
                Icon(painterResource(icon), stringResource(Res.string.like))
            }
            FilledIconToggleButton(on, { on = it }, IconButtonDefaults.toggleableShapes()) {
                Icon(painterResource(icon), stringResource(Res.string.like))
            }
        }
    }
    sample("FilledIconButton: S, M, L") {
        Side {
            FilledIconButton({}, IconButtonDefaults.shapes()) { Glyph(Design.drawable.add) }
            FilledIconButton(
                {},
                IconButtonDefaults.shapes(
                    IconButtonDefaults.mediumRoundShape,
                    IconButtonDefaults.mediumPressedShape,
                ),
                Modifier.size(IconButtonDefaults.mediumContainerSize()),
            ) {
                Glyph(Design.drawable.add)
            }
            FilledIconButton(
                {},
                IconButtonDefaults.shapes(
                    IconButtonDefaults.largeRoundShape,
                    IconButtonDefaults.largePressedShape,
                ),
                Modifier.size(IconButtonDefaults.largeContainerSize()),
            ) {
                Icon(
                    painterResource(Design.drawable.add),
                    null,
                    Modifier.size(IconButtonDefaults.largeIconSize),
                )
            }
        }
    }
}

@Composable internal fun Glyph(icon: DrawableResource) = Icon(painterResource(icon), null)
