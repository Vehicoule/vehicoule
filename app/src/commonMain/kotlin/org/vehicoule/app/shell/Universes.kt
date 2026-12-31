package org.vehicoule.app.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Universe
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.all
import org.vehicoule.app.res.animes
import org.vehicoule.app.res.books
import org.vehicoule.app.res.comics
import org.vehicoule.app.res.films
import org.vehicoule.app.res.mangas
import org.vehicoule.app.res.music
import org.vehicoule.app.res.novels
import org.vehicoule.app.res.sections
import org.vehicoule.app.res.series
import org.vehicoule.app.res.video
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.books
import org.vehicoule.design.res.check
import org.vehicoule.design.res.music
import org.vehicoule.design.res.open
import org.vehicoule.design.res.video

internal val Universe.title: StringResource
    get() =
        when (this) {
            Universe.MUSIC -> Res.string.music
            Universe.VIDEO -> Res.string.video
            Universe.BOOKS -> Res.string.books
        }

internal val Universe.icon: DrawableResource
    get() =
        when (this) {
            Universe.MUSIC -> Design.drawable.music
            Universe.VIDEO -> Design.drawable.video
            Universe.BOOKS -> Design.drawable.books
        }

/** The first one is everything. Music has none. */
private val Universe.sections: List<StringResource>
    get() =
        when (this) {
            Universe.MUSIC -> emptyList()
            Universe.VIDEO ->
                listOf(Res.string.all, Res.string.films, Res.string.series, Res.string.animes)
            Universe.BOOKS ->
                listOf(Res.string.all, Res.string.novels, Res.string.mangas, Res.string.comics)
        }

/** Only the current one shows its word. It takes the room left when the group [fills] its place. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Universes(places: Places, modifier: Modifier = Modifier, fills: Boolean = false) {
    // A pointer needs less than a finger, and the sidebar is not wide.
    val touch = if (fills && LocalFrame.current.bar > 0.dp) 0.dp else 48.dp
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides touch) {
        Buttons(places, modifier, fills)
    }
}

@Composable
private fun Buttons(places: Places, modifier: Modifier, fills: Boolean) =
    Row(
        modifier.selectableGroup(),
        Arrangement.spacedBy(Joined.space),
        Alignment.CenterVertically,
    ) {
        Universe.entries.forEachIndexed { i, it ->
            val on = it == places.universe
            if (on && it.sections.isNotEmpty()) Split(places, Modifier.weight(1f, fills), fills)
            else One(it, on, { places.choose(it) }, i, if (on) Modifier.weight(1f, fills) else null)
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun One(it: Universe, on: Boolean, onChoose: () -> Unit, i: Int, place: Modifier?) {
    val name = stringResource(it.title)
    val touch = LocalMinimumInteractiveComponentSize.current > 0.dp
    ToggleButton(
        on,
        { onChoose() },
        // Only one is on at a time.
        (place ?: Modifier).semantics { role = Role.RadioButton },
        shapes = Joined.toggle(i, Universe.entries.size),
        colors =
            ToggleButtonDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        contentPadding = PaddingValues(horizontal = if (touch) 14.dp else 11.dp),
    ) {
        Word(it, if (on) name else null, if (on) null else name)
    }
}

@Composable
private fun RowScope.Word(it: Universe, name: String?, spoken: String?) {
    // The word matters more: where there is no room for both, it stays.
    val both = name == null || !LocalFrame.current.narrow
    if (both) Icon(painterResource(it.icon), spoken, Modifier.size(20.dp))
    if (name != null)
        Text(
            name,
            Modifier.padding(start = if (both) 6.dp else 0.dp).weight(1f, fill = false),
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        )
}

/** The current universe when it has sections: the arrow opens them, the name says which one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Split(places: Places, modifier: Modifier, fills: Boolean) {
    var open by remember { mutableStateOf(false) }
    val turn by
        animateFloatAsState(
            if (open) 180f else 0f,
            // The guidelines ask for no bounce here.
            MaterialTheme.motionScheme.defaultEffectsSpec(),
        )
    val universe = places.universe
    val touch = LocalMinimumInteractiveComponentSize.current > 0.dp
    Box(modifier) {
        SplitButtonLayout(
            {
                SplitButtonDefaults.LeadingButton(
                    { places.choose(universe) },
                    if (fills) Modifier.fillMaxWidth() else Modifier,
                    shapes = Joined.splitStart,
                    contentPadding = PaddingValues(start = 12.dp, end = 10.dp),
                ) {
                    Word(universe, stringResource(sectionName(places)), null)
                }
            },
            {
                SplitButtonDefaults.TrailingButton(
                    open,
                    { open = it },
                    // The official one is as wide as a finger.
                    if (touch) Modifier else Modifier.width(36.dp),
                    shapes = Joined.splitEnd,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Icon(
                        painterResource(Design.drawable.open),
                        stringResource(Res.string.sections),
                        Modifier.size(SplitButtonDefaults.TrailingIconSize).graphicsLayer {
                            rotationZ = turn
                        },
                    )
                }
                // On the edge of the arrow that opens it.
                Sections(places, open) { open = false }
            },
        )
    }
}

private fun sectionName(places: Places) =
    places.universe.sections.getOrNull(places.section).takeIf { places.section > 0 }
        ?: places.universe.title

/** For the folded rail. There is no arrow there: the current universe opens its sections. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UniverseColumn(places: Places) =
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(Joined.space)) {
        Universe.entries.forEachIndexed { i, universe ->
            val on = universe == places.universe
            var open by remember { mutableStateOf(false) }
            Box {
                Named(stringResource(if (on) sectionName(places) else universe.title)) { name ->
                    FilledIconToggleButton(
                        on,
                        {
                            if (!on || universe.sections.isEmpty()) places.choose(universe)
                            else open = true
                        },
                        Joined.column(i, Universe.entries.size),
                        Modifier.size(48.dp, 44.dp).semantics { role = Role.RadioButton },
                        colors =
                            IconButtonDefaults.filledIconToggleButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                    ) {
                        Icon(painterResource(universe.icon), name)
                    }
                }
                if (on) Sections(places, open) { open = false }
            }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Sections(places: Places, open: Boolean, onClose: () -> Unit) {
    val names = places.universe.sections
    DropdownMenuPopup(open, onClose, popupPositionProvider = menuPlace()) {
        DropdownMenuGroup(MenuDefaults.groupShapes()) {
            names.forEachIndexed { i, name ->
                SelectableDropdownMenuItem(
                    selected = i == places.section,
                    onClick = {
                        places.section = i
                        onClose()
                    },
                    text = { Text(stringResource(name)) },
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
