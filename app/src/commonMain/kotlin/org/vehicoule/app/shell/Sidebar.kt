package org.vehicoule.app.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Library
import org.vehicoule.api.Pin
import org.vehicoule.app.demo.DemoCover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.fold
import org.vehicoule.app.res.pin_page
import org.vehicoule.app.res.pinned
import org.vehicoule.app.res.settings
import org.vehicoule.app.res.unfold
import org.vehicoule.app.res.unpin
import org.vehicoule.design.Controls
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.fold
import org.vehicoule.design.res.settings
import org.vehicoule.design.res.unfold

private val Folded = 80.dp
private val Open = 256.dp

/** [onFold] is null when the window is too narrow to open it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Sidebar(places: Places, library: Library, folded: Boolean, onFold: (() -> Unit)?) {
    val pins by
        remember(library, places.universe) { library.pins(places.universe) }
            .collectAsState(emptyList())
    val motion = MaterialTheme.motionScheme
    val width by animateDpAsState(if (folded) Folded else Open, motion.defaultEffectsSpec())
    Box(Modifier.width(width).fillMaxHeight().clipToBounds()) {
        AnimatedContent(
            folded,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith
                    fadeOut(motion.fastEffectsSpec()) using
                    null
            },
        ) { small ->
            // Each keeps its own width while the bar takes the other one.
            Box(
                Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                    .width(if (small) Folded else Open),
            ) {
                if (small) Rail(places, library, pins, onFold)
                else Lines(places, library, pins, onFold ?: {})
            }
        }
    }
}

@Composable
private fun Lines(places: Places, library: Library, pins: List<Pin>, onFold: () -> Unit) {
    val scope = rememberCoroutineScope()
    val page = places.pages.lastOrNull()?.page
    Column(
        Modifier.fillMaxHeight()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
            ),
    ) {
        // On the line of the window's own buttons.
        Box(
            Modifier.fillMaxWidth()
                .height(LocalFrame.current.bar.coerceAtLeast(52.dp))
                .padding(horizontal = 8.dp),
            Alignment.CenterEnd,
        ) {
            IconButton(onFold, Controls.icon) {
                Icon(painterResource(Design.drawable.fold), stringResource(Res.string.fold))
            }
        }
        Universes(places, Modifier.fillMaxWidth().padding(horizontal = 12.dp), fills = true)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(Tab.entries) { tab ->
                val on = tab == places.tab && page != SETTINGS && pins.none { it.page == page }
                Line(on, { places.choose(tab) }, stringResource(tab.title)) {
                    Icon(painterResource(tab.icon(places.universe, on)), null)
                }
            }
            val item = pinnable(page)
            val missing = item != null && pins.none { it.page == page }
            if (pins.isNotEmpty() || missing)
                item("pinned") {
                    Text(
                        stringResource(Res.string.pinned),
                        Modifier.padding(start = 14.dp, top = 18.dp, bottom = 2.dp).semantics {
                            heading()
                        },
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            items(pins, { it.page }) { pin ->
                Unpinnable({ scope.launch { library.unpin(pin) } }, Modifier.animateItem()) { menu
                    ->
                    Line(
                        pin.page == page,
                        { places.open(pin.page) },
                        pin.title,
                        onLongClick = menu,
                    ) {
                        DemoCover(pin.cover, MaterialTheme.shapes.small, Modifier.size(32.dp))
                    }
                }
            }
            if (missing)
                item("pin") {
                    Line(
                        false,
                        { scope.launch { library.pin(item, true) } },
                        stringResource(Res.string.pin_page),
                        Modifier.animateItem(),
                    ) {
                        Icon(painterResource(Design.drawable.add), null)
                    }
                }
        }
        Line(
            page == SETTINGS,
            { places.open(SETTINGS) },
            stringResource(Res.string.settings),
            Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp),
        ) {
            Icon(painterResource(Design.drawable.settings), null)
        }
    }
}

/** As wide as the sidebar: the one of the open page is ink. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Line(
    selected: Boolean,
    onClick: () -> Unit,
    text: String,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    leading: @Composable () -> Unit,
) =
    ListItem(
        selected = selected,
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp).semantics { role = Role.Tab },
        leadingContent = leading,
        onLongClick = onLongClick,
        shapes = Controls.line,
        colors =
            ListItemDefaults.colors(
                containerColor = Color.Transparent,
                leadingContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        Text(
            text,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
        )
    }

/** The official rail, folded: icons alone, whose names come under the pointer. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Rail(places: Places, library: Library, pins: List<Pin>, onUnfold: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    val page = places.pages.lastOrNull()?.page
    WideNavigationRail(
        Modifier.width(Folded),
        colors = WideNavigationRailDefaults.colors(containerColor = Color.Transparent),
        windowInsets =
            WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
        contentPadding =
            PaddingValues(top = LocalFrame.current.bar.coerceAtLeast(8.dp), bottom = 8.dp),
    ) {
        // One column that scrolls: a phone on its side has no room for all of it.
        Column(Modifier.width(Folded).fillMaxHeight(), Arrangement.Top, Middle) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                Arrangement.spacedBy(4.dp),
                Middle,
            ) {
                UniverseColumn(places)
                Box(Modifier.height(8.dp))
                Tab.entries.forEach { tab ->
                    val on = tab == places.tab && page != SETTINGS && pins.none { it.page == page }
                    Named(stringResource(tab.title)) { name ->
                        WideNavigationRailItem(
                            on,
                            { places.choose(tab) },
                            { Icon(painterResource(tab.icon(places.universe, on)), name) },
                            label = null,
                            railExpanded = false,
                        )
                    }
                }
                if (pins.isNotEmpty())
                    HorizontalDivider(
                        Modifier.width(48.dp).padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outline,
                    )
                for (pin in pins) Unpinnable({ scope.launch { library.unpin(pin) } }) {
                    Named(pin.title) { name ->
                        // Ink around the cover when its page is open.
                        FilledIconToggleButton(
                            pin.page == page,
                            { places.open(pin.page) },
                            Controls.toggle,
                            Modifier.size(48.dp, 44.dp).semantics {
                                contentDescription = name
                                role = Role.Tab
                            },
                            colors =
                                IconButtonDefaults.filledIconToggleButtonColors(Color.Transparent),
                        ) {
                            DemoCover(pin.cover, MaterialTheme.shapes.small, Modifier.size(36.dp))
                        }
                    }
                }
            }
            if (onUnfold != null)
                Named(stringResource(Res.string.unfold)) { name ->
                    IconButton(onUnfold, Controls.icon) {
                        Icon(painterResource(Design.drawable.unfold), name)
                    }
                }
            Named(stringResource(Res.string.settings)) { name ->
                WideNavigationRailItem(
                    page == SETTINGS,
                    { places.open(SETTINGS) },
                    { Icon(painterResource(Design.drawable.settings), name) },
                    label = null,
                    railExpanded = false,
                )
            }
        }
    }
}

private val Middle = Alignment.CenterHorizontally

/** The name of an icon that stands alone, under the pointer or a long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Named(name: String, content: @Composable (String) -> Unit) =
    TooltipBox(
        TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.End),
        { PlainTooltip { Text(name) } },
        rememberTooltipState(),
    ) {
        content(name)
    }

/** A right click or a long press offers to take the pin away. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Unpinnable(
    onUnpin: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (menu: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(
        modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        event.changes.forEach { it.consume() }
                        open = true
                    }
                }
            }
        },
    ) {
        content { open = true }
        DropdownMenuPopup(open, { open = false }, popupPositionProvider = menuPlace()) {
            DropdownMenuGroup(MenuDefaults.groupShapes()) {
                DropdownMenuItem(
                    onClick = {
                        open = false
                        onUnpin()
                    },
                    text = { Text(stringResource(Res.string.unpin)) },
                )
            }
        }
    }
}
