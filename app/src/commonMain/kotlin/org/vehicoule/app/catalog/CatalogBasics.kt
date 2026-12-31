package org.vehicoule.app.catalog

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.all
import org.vehicoule.app.res.animes
import org.vehicoule.app.res.films
import org.vehicoule.app.res.like
import org.vehicoule.app.res.sample_main
import org.vehicoule.app.res.sections
import org.vehicoule.app.res.series
import org.vehicoule.app.res.video
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.allDrawableResources
import org.vehicoule.design.res.check
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.open
import org.vehicoule.design.res.video

internal fun LazyListScope.colors() {
    sample("surface, surfaceContainer, surfaceContainerHighest, surfaceContainerLow", mark = null) {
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
    sample("primary, secondaryContainer", mark = null) {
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
    sample("outline, outlineVariant", mark = null) {
        with(MaterialTheme.colorScheme) {
            Side {
                Swatch("outline", outline, Color.Black, Color.Black)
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
    for ((name, style) in styles) sample(name, mark = null) {
        Text("Où tu vas, 帰り道, Vol. 1", style = style())
    }
}

internal fun LazyListScope.icons() =
    sample("Material Symbols Rounded, 24 dp, 400", mark = null) {
        Side {
            for ((name, icon) in Design.allDrawableResources) {
                Column(Modifier.width(96.dp)) {
                    Icon(painterResource(icon), null)
                    Text(
                        name,
                        Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.buttons() {
    sample("Button") {
        Side {
            Button({}, Controls.button()) { Text(stringResource(Res.string.sample_main)) }
            Button({}, Controls.button()) {
                Icon(
                    painterResource(Design.drawable.add),
                    null,
                    Modifier.padding(end = ButtonDefaults.IconSpacing)
                        .size(ButtonDefaults.IconSize),
                )
                Text(stringResource(Res.string.sample_main))
            }
            Button({}, Controls.button(), enabled = false) {
                Text(stringResource(Res.string.sample_main))
            }
        }
    }
    sample("FilledTonalButton") {
        FilledTonalButton({}, Controls.button(), colors = Quiet.button) {
            Text(stringResource(Res.string.sample_main))
        }
    }
    sample("OutlinedButton") {
        OutlinedButton({}, Controls.button()) {
            Text(stringResource(Res.string.sample_main))
        }
    }
    sample("TextButton") {
        TextButton({}, Controls.button()) { Text(stringResource(Res.string.sample_main)) }
    }
    sample("SplitButtonLayout") { Sections() }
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
                    Controls.button(height),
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

/** A universe that has sections, such as video: the arrow opens them, the name says which one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Sections() {
    val names =
        listOf(Res.string.all, Res.string.films, Res.string.series, Res.string.animes).map {
            stringResource(it)
        }
    var open by remember { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val turn by
        animateFloatAsState(
            if (open) 180f else 0f,
            MaterialTheme.motionScheme.defaultSpatialSpec(),
        )
    Box {
        SplitButtonLayout(
            {
                SplitButtonDefaults.LeadingButton({}, shapes = Joined.splitStart) {
                    Icon(
                        painterResource(Design.drawable.video),
                        null,
                        Modifier.size(SplitButtonDefaults.LeadingIconSize),
                    )
                    Text(
                        if (chosen == 0) stringResource(Res.string.video) else names[chosen],
                        Modifier.padding(start = ButtonDefaults.IconSpacing),
                    )
                }
            },
            {
                SplitButtonDefaults.TrailingButton(open, { open = it }, shapes = Joined.splitEnd) {
                    Icon(
                        painterResource(Design.drawable.open),
                        stringResource(Res.string.sections),
                        Modifier.size(SplitButtonDefaults.TrailingIconSize).graphicsLayer {
                            rotationZ = turn
                        },
                    )
                }
            },
        )
        DropdownMenuPopup(open, { open = false }, popupPositionProvider = menuPlace()) {
            DropdownMenuGroup(MenuDefaults.groupShapes()) {
                names.forEachIndexed { i, name ->
                    SelectableDropdownMenuItem(
                        selected = i == chosen,
                        onClick = {
                            chosen = i
                            open = false
                        },
                        text = { Text(name) },
                        shapes = Controls.menuItem(i, names.size),
                        selectedLeadingIcon = {
                            Icon(
                                painterResource(Design.drawable.check),
                                null,
                                Modifier.size(MenuDefaults.LeadingIconSize),
                            )
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.iconButtons() {
    sample("IconButton, FilledIconButton, FilledTonalIconButton, OutlinedIconButton") {
        val shapes = Controls.icon
        Side {
            IconButton({}, shapes) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
            FilledIconButton({}, shapes) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
            FilledTonalIconButton({}, shapes, colors = Quiet.icon) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
            OutlinedIconButton({}, shapes) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
        }
    }
    sample("IconToggleButton, FilledIconToggleButton") {
        var on by rememberSaveable { mutableStateOf(true) }
        val icon = if (on) Design.drawable.heart_on else Design.drawable.heart
        Side {
            IconToggleButton(on, { on = it }, Controls.toggle) {
                Icon(painterResource(icon), stringResource(Res.string.like))
            }
            FilledIconToggleButton(on, { on = it }, Controls.toggle) {
                Icon(painterResource(icon), stringResource(Res.string.like))
            }
        }
    }
    sample("FilledIconButton: S, M, L") {
        Side {
            FilledIconButton({}, Controls.icon) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
            FilledIconButton(
                {},
                IconButtonShapes(Controls.shape, IconButtonDefaults.mediumPressedShape),
                Modifier.size(IconButtonDefaults.mediumContainerSize()),
            ) {
                Glyph(Design.drawable.add, stringResource(Res.string.sample_main))
            }
            FilledIconButton(
                {},
                IconButtonShapes(Controls.shape, IconButtonDefaults.largePressedShape),
                Modifier.size(IconButtonDefaults.largeContainerSize()),
            ) {
                Icon(
                    painterResource(Design.drawable.add),
                    stringResource(Res.string.sample_main),
                    Modifier.size(IconButtonDefaults.largeIconSize),
                )
            }
        }
    }
}

/** [name] is what a screen reader says: none when a word next to the icon says it already. */
@Composable
internal fun Glyph(icon: DrawableResource, name: String? = null) = Icon(painterResource(icon), name)
