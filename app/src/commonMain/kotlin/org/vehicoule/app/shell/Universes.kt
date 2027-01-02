package org.vehicoule.app.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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
import org.vehicoule.design.res.books_on
import org.vehicoule.design.res.check
import org.vehicoule.design.res.music
import org.vehicoule.design.res.open
import org.vehicoule.design.res.video
import org.vehicoule.design.res.video_on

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

/** Filled for the current one. The note is the same: it has nothing to fill. */
private val Universe.iconOn: DrawableResource
    get() =
        when (this) {
            Universe.MUSIC -> Design.drawable.music
            Universe.VIDEO -> Design.drawable.video_on
            Universe.BOOKS -> Design.drawable.books_on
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

/** Only the current one shows its word. */
@Composable
internal fun Universes(places: Places, modifier: Modifier = Modifier) =
    Row(
        modifier.selectableGroup(),
        Arrangement.spacedBy(Joined.space),
        Alignment.CenterVertically,
    ) {
        Universe.entries.forEachIndexed { i, it ->
            val on = it == places.universe
            if (on && it.sections.isNotEmpty()) Split(places)
            else One(it, on, i) { places.choose(it) }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun One(it: Universe, on: Boolean, i: Int, onChoose: () -> Unit) {
    val name = stringResource(it.title)
    Named(name, !on, under = true) { _ ->
        ToggleButton(
            on,
            { onChoose() },
            // Only one is on at a time.
            Modifier.semantics { role = Role.RadioButton },
            shapes = Joined.toggle(i, Universe.entries.size),
            colors =
                with(MaterialTheme.colorScheme) {
                    if (LocalOverImage.current)
                        ToggleButtonDefaults.colors(
                            containerColor = Color.Black,
                            contentColor = Color.White,
                            checkedContainerColor = Color.White,
                            checkedContentColor = Color.Black,
                        )
                    else ToggleButtonDefaults.colors(containerColor = quiet())
                },
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) {
            Word(it, if (on) name else null, if (on) null else name, !LocalFrame.current.tight)
        }
    }
}

@Composable
private fun RowScope.Word(it: Universe, name: String?, spoken: String?, room: Boolean) {
    // The word matters more: where there is no room for both, it stays.
    val both = name == null || room
    if (both)
        Icon(
            painterResource(if (name == null) it.icon else it.iconOn),
            spoken,
            Modifier.size(20.dp),
        )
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
private fun Split(places: Places) {
    var open by remember { mutableStateOf(false) }
    val turn by
        animateFloatAsState(
            if (open) 180f else 0f,
            // The guidelines ask for no bounce here.
            MaterialTheme.motionScheme.defaultEffectsSpec(),
        )
    val universe = places.universe
    SplitButtonLayout(
        {
            SplitButtonDefaults.LeadingButton(
                { places.choose(universe) },
                // It is the one that is on, like the official buttons beside it.
                Modifier.semantics {
                    role = Role.RadioButton
                    toggleableState = ToggleableState.On
                },
                shapes = Joined.splitStart,
                contentPadding = PaddingValues(start = 12.dp, end = 10.dp),
            ) {
                Word(
                    universe,
                    stringResource(sectionName(places)),
                    null,
                    !LocalFrame.current.narrow,
                )
            }
        },
        {
            val sections = stringResource(Res.string.sections)
            Named(sections, under = true) {
                SplitButtonDefaults.TrailingButton(
                    open,
                    { open = it },
                    shapes = Joined.splitEnd,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Icon(
                        painterResource(Design.drawable.open),
                        sections,
                        Modifier.size(SplitButtonDefaults.TrailingIconSize).graphicsLayer {
                            rotationZ = turn
                        },
                    )
                }
            }
            // On the edge of the arrow that opens it.
            Sections(places, open) { open = false }
        },
    )
}

private fun sectionName(places: Places) =
    places.universe.sections.getOrNull(places.section).takeIf { places.section > 0 }
        ?: places.universe.title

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
