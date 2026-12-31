package org.vehicoule.app.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExpandedDockedSearchBarWithGap
import androidx.compose.material3.ExpandedFullScreenContainedSearchBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.back
import org.vehicoule.app.res.download
import org.vehicoule.app.res.explore
import org.vehicoule.app.res.home
import org.vehicoule.app.res.library
import org.vehicoule.app.res.like
import org.vehicoule.app.res.menu
import org.vehicoule.app.res.sample_menu
import org.vehicoule.app.res.sample_name
import org.vehicoule.app.res.sample_switch
import org.vehicoule.app.res.sample_switch_why
import org.vehicoule.app.res.search
import org.vehicoule.app.res.search_hint
import org.vehicoule.app.shell.blockColors
import org.vehicoule.design.Controls
import org.vehicoule.design.Quiet
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.res.download
import org.vehicoule.design.res.explore
import org.vehicoule.design.res.explore_on
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.home
import org.vehicoule.design.res.home_on
import org.vehicoule.design.res.menu
import org.vehicoule.design.res.menu_open
import org.vehicoule.design.res.music_library
import org.vehicoule.design.res.music_library_on
import org.vehicoule.design.res.playlist_add
import org.vehicoule.design.res.search

private class Tab(val name: StringResource, val off: DrawableResource, val on: DrawableResource)

private val tabs =
    listOf(
        Tab(Res.string.home, Design.drawable.home, Design.drawable.home_on),
        Tab(Res.string.explore, Design.drawable.explore, Design.drawable.explore_on),
        Tab(Res.string.library, Design.drawable.music_library, Design.drawable.music_library_on),
    )

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.bars() {
    sample("ShortNavigationBar") {
        var tab by rememberSaveable { mutableIntStateOf(2) }
        // It fills the width by itself. Told to, it gives the whole width to its first tab.
        Box(Modifier.widthIn(max = 420.dp)) {
            ShortNavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                windowInsets = WindowInsets(0),
            ) {
                tabs.forEachIndexed { i, it ->
                    ShortNavigationBarItem(
                        i == tab,
                        { tab = i },
                        {
                            Icon(
                                painterResource(if (i == tab) it.on else it.off),
                                stringResource(it.name),
                            )
                        },
                        label = null,
                    )
                }
            }
        }
    }
    sample("WideNavigationRail") { Rail() }
    sample("LargeFlexibleTopAppBar") {
        LargeFlexibleTopAppBar(
            { Text(stringResource(Res.string.library)) },
            navigationIcon = {
                IconButton({}, Controls.icon) {
                    Glyph(Design.drawable.back, stringResource(Res.string.back))
                }
            },
            actions = {
                IconButton({}, Controls.icon) {
                    Glyph(Design.drawable.search, stringResource(Res.string.search))
                }
            },
            windowInsets = WindowInsets(0),
        )
    }
}

/** It folds with the official movement: the arrow opens and closes it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Rail() {
    var tab by rememberSaveable { mutableIntStateOf(2) }
    val state = rememberWideNavigationRailState()
    val scope = rememberCoroutineScope()
    val expanded = state.targetValue == WideNavigationRailValue.Expanded
    WideNavigationRail(
        Modifier.height(340.dp),
        state,
        header = {
            IconButton(
                { scope.launch { state.toggle() } },
                Controls.icon,
                // Over the icons of the tabs, which are in the middle of the folded rail.
                Modifier.padding(start = 24.dp),
            ) {
                Icon(
                    painterResource(
                        if (expanded) Design.drawable.menu_open else Design.drawable.menu,
                    ),
                    stringResource(Res.string.menu),
                )
            }
        },
        windowInsets = WindowInsets(0),
    ) {
        tabs.forEachIndexed { i, it ->
            WideNavigationRailItem(
                i == tab,
                { tab = i },
                { Glyph(if (i == tab) it.on else it.off) },
                { Text(stringResource(it.name)) },
                railExpanded = expanded,
            )
        }
    }
}

internal fun LazyListScope.fields() {
    sample("SearchBar") { Search() }
    sample("TextField", Mark.M3) {
        TextField(
            rememberTextFieldState(),
            label = { Text(stringResource(Res.string.sample_name)) },
            shape = Controls.shape,
            colors =
                TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
        )
    }
    sample("Switch", Mark.M3) {
        var on by rememberSaveable { mutableStateOf(true) }
        Side {
            Switch(on, { on = it })
            Switch(!on, { on = !it })
            Switch(checked = true, null, enabled = false)
        }
    }
    sample("SegmentedListItem, Switch") { Setting() }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Setting() {
    var on by rememberSaveable { mutableStateOf(true) }
    SegmentedListItem(
        checked = on,
        onCheckedChange = { on = it },
        shapes = ListItemDefaults.segmentedShapes(0, 1),
        // Said as the switch it holds: the row alone would be a checkbox.
        modifier = Modifier.semantics { role = Role.Switch },
        // The switch says it is on: the row does not turn to ink as well.
        colors = blockColors(),
        trailingContent = { Switch(on, null) },
        supportingContent = { Text(stringResource(Res.string.sample_switch_why)) },
    ) {
        Text(stringResource(Res.string.sample_switch))
    }
}

/** Full screen on the phone, under the field when there is room. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Search() = BoxWithConstraints {
    val state = rememberSearchBarState()
    val text = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    // The field stays grey on the white page that opens: by default, both would be white.
    val grey = MaterialTheme.colorScheme.surfaceContainerHigh
    val open =
        SearchBarDefaults.colors(
            MaterialTheme.colorScheme.surface,
            inputFieldColors =
                SearchBarDefaults.inputFieldColors(
                    focusedContainerColor = grey,
                    unfocusedContainerColor = grey,
                ),
        )
    val field =
        @Composable {
            SearchBarDefaults.InputField(
                text,
                state,
                // Or the field would shrink when it opens.
                modifier = Modifier.fillMaxWidth(),
                onSearch = { scope.launch { state.animateToCollapsed() } },
                placeholder = { Text(stringResource(Res.string.search_hint)) },
                shape = Controls.shape,
                colors = open.inputFieldColors,
                leadingIcon = {
                    if (state.currentValue == SearchBarValue.Expanded)
                        IconButton(
                            { scope.launch { state.animateToCollapsed() } },
                            Controls.icon,
                        ) {
                            Icon(
                                painterResource(Design.drawable.back),
                                stringResource(Res.string.back),
                            )
                        }
                    else
                        Icon(
                            painterResource(Design.drawable.search),
                            stringResource(Res.string.search),
                        )
                },
            )
        }
    SearchBar(state, field, Modifier.widthIn(max = 560.dp), Controls.shape)
    if (maxWidth > 400.dp)
        ExpandedDockedSearchBarWithGap(
            state,
            field,
            shape = Controls.shape,
            // Around rows of 16 dp, 4 dp away from them.
            dropdownShape = MaterialTheme.shapes.largeIncreased,
            colors = open,
        ) {
            Found(4.dp)
        }
    else
        ExpandedFullScreenContainedSearchBar(
            state,
            field,
            collapsedShape = Controls.shape,
            colors = open,
        ) {
            Found(8.dp)
        }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Found(space: Dp) =
    Column(
        Modifier.padding(space),
        Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        val names = listOf("Boogie Belgique", "Blueberry Hill", "Black Train")
        names.forEachIndexed { i, name ->
            SegmentedListItem({}, ListItemDefaults.segmentedShapes(i, names.size)) { Text(name) }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.progress() {
    sample("LoadingIndicator, ContainedLoadingIndicator") {
        Side {
            LoadingIndicator()
            ContainedLoadingIndicator()
        }
    }
    sample("LinearWavyProgressIndicator") {
        LinearWavyProgressIndicator({ 0.4f }, trackColor = MaterialTheme.colorScheme.outline)
    }
    sample("CircularWavyProgressIndicator") {
        CircularWavyProgressIndicator({ 0.4f }, trackColor = MaterialTheme.colorScheme.outline)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.menus() {
    sample("ModalBottomSheet", Mark.M3) {
        var open by remember { mutableStateOf(false) }
        FilledTonalButton({ open = true }, Controls.button(), colors = Quiet.button) {
            Text(stringResource(Res.string.sample_menu))
        }
        if (open) {
            ModalBottomSheet({ open = false }) {
                val lines = choices()
                Column(
                    Modifier.padding(horizontal = 16.dp),
                    Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    lines.forEachIndexed { i, (icon, name) ->
                        SegmentedListItem(
                            { open = false },
                            ListItemDefaults.segmentedShapes(i, lines.size),
                            leadingContent = { Glyph(icon) },
                            colors = blockColors(),
                        ) {
                            Text(name)
                        }
                    }
                }
            }
        }
    }
    sample("DropdownMenuPopup, DropdownMenuGroup, DropdownMenuItem") {
        var open by remember { mutableStateOf(false) }
        Box {
            FilledTonalButton({ open = true }, Controls.button(), colors = Quiet.button) {
                Text(stringResource(Res.string.sample_menu))
            }
            DropdownMenuPopup(open, { open = false }, popupPositionProvider = menuPlace()) {
                DropdownMenuGroup(MenuDefaults.groupShapes()) {
                    val lines = choices()
                    lines.forEachIndexed { i, (icon, name) ->
                        DropdownMenuItem(
                            onClick = { open = false },
                            text = { Text(name) },
                            shape = Controls.menuItem(i, lines.size).shape,
                            leadingIcon = {
                                Icon(
                                    painterResource(icon),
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
}

@Composable
private fun choices() =
    listOf(
        Design.drawable.heart to stringResource(Res.string.like),
        Design.drawable.playlist_add to stringResource(Res.string.add_to_playlist),
        Design.drawable.download to stringResource(Res.string.download),
    )
