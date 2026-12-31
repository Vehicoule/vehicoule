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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.WideNavigationRailItemDefaults
import androidx.compose.material3.WideNavigationRailValue.Collapsed
import androidx.compose.material3.WideNavigationRailValue.Expanded
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import org.vehicoule.design.res.menu
import org.vehicoule.design.res.menu_open
import org.vehicoule.design.res.settings

private val Folded = 96.dp
private val Open = 256.dp

// What the official item puts around its name: with this width, the mark of the open page fills the
// rail, as the guidelines allow, instead of stopping at the end of the word.
private val NameWidth = Open - 20.dp * 2 - 16.dp * 2 - 24.dp - 8.dp

/**
 * The official rail, which grows and folds in one movement. Folded or not, everything stays at the
 * same place. [onFold] is null when the window is too narrow to open it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Sidebar(places: Places, library: Library, folded: Boolean, onFold: (() -> Unit)?) {
    val pins by
        remember(library, places.universe) { library.pins(places.universe) }
            .collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    val rail = rememberWideNavigationRailState(if (folded) Collapsed else Expanded)
    LaunchedEffect(folded) { if (folded) rail.collapse() else rail.expand() }
    val page = places.pages.lastOrNull()?.page
    val fade =
        with(MaterialTheme.motionScheme) {
            fadeIn(defaultEffectsSpec()) togetherWith fadeOut(fastEffectsSpec())
        }
    val space by
        animateDpAsState(
            if (folded) 16.dp else 0.dp,
            MaterialTheme.motionScheme.defaultSpatialSpec(),
        )
    // Half way, when the official item has faded its name out to bring it to its other place.
    val beside by remember { derivedStateOf { space < 8.dp } }
    WideNavigationRail(
        Modifier.widthIn(max = Open),
        rail,
        colors = WideNavigationRailDefaults.colors(containerColor = Color.Transparent),
        windowInsets =
            WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
        contentPadding =
            PaddingValues(top = LocalFrame.current.bar.coerceAtLeast(8.dp), bottom = 8.dp),
    ) {
        // One column, because the pins scroll: the rail itself never does.
        Column(Modifier.fillMaxHeight()) {
            if (onFold != null) Menu(folded, onFold)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                Arrangement.spacedBy(space.coerceAtLeast(0.dp)),
            ) {
                AnimatedContent(folded, transitionSpec = { fade }) { small ->
                    if (small) Box(Modifier.padding(start = 24.dp)) { UniverseColumn(places) }
                    else
                        Universes(
                            places,
                            Modifier.padding(start = 20.dp, bottom = 12.dp).width(Open - 40.dp),
                            fills = true,
                        )
                }
                Tab.entries.forEach { tab ->
                    val on = tab == places.tab && page != SETTINGS && pins.none { it.page == page }
                    Item(on, { places.choose(tab) }, stringResource(tab.title), folded, beside) {
                        Icon(painterResource(tab.icon(places.universe, on)), null)
                    }
                }
                Pins(places, library, pins, folded, beside, page)
            }
            Item(
                page == SETTINGS,
                { places.open(SETTINGS) },
                stringResource(Res.string.settings),
                folded,
                beside,
            ) {
                Icon(painterResource(Design.drawable.settings), null)
            }
        }
    }
}

/** Over the icons of the rail. It says what it does, and never moves. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Menu(folded: Boolean, onFold: () -> Unit) =
    Box(Modifier.padding(start = 24.dp, bottom = 8.dp)) {
        Named(stringResource(if (folded) Res.string.unfold else Res.string.fold)) { name ->
            IconButton(onFold, Controls.icon) {
                Icon(
                    painterResource(
                        if (folded) Design.drawable.menu else Design.drawable.menu_open,
                    ),
                    name,
                )
            }
        }
    }

/** The name goes under the icon when [folded], and is [beside] it otherwise. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Item(
    selected: Boolean,
    onClick: () -> Unit,
    name: String,
    folded: Boolean,
    beside: Boolean,
    icon: @Composable () -> Unit,
) =
    WideNavigationRailItem(
        selected,
        onClick,
        icon,
        { Name(name, beside) },
        railExpanded = !folded,
    )

/** Its width never changes, so that nothing jumps when the rail folds. */
@Composable
private fun Name(name: String, beside: Boolean) =
    Text(
        name,
        Modifier.width(NameWidth),
        textAlign = if (beside) TextAlign.Start else TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
    )

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Pins(
    places: Places,
    library: Library,
    pins: List<Pin>,
    folded: Boolean,
    beside: Boolean,
    page: String?,
) {
    val scope = rememberCoroutineScope()
    val item = pinnable(page)
    val missing = item != null && pins.none { it.page == page }
    if (!folded && (pins.isNotEmpty() || missing))
        Text(
            stringResource(Res.string.pinned),
            Modifier.padding(start = 36.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
            MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
    for (pin in pins) key(pin.page) {
        Unpinnable({ scope.launch { library.unpin(pin) } }) {
            // Folded, a cover says enough: its name comes under the pointer.
            Named(pin.title, folded) { name ->
                WideNavigationRailItem(
                    pin.page == page,
                    { places.open(pin.page) },
                    {
                        DemoCover(pin.cover, MaterialTheme.shapes.small, Modifier.size(32.dp))
                    },
                    { if (beside) Name(name, true) },
                    railExpanded = !folded,
                    Modifier.semantics { contentDescription = name },
                    // A cover is larger than an icon: the mark around it is not.
                    indicatorPadding =
                        WideNavigationRailItemDefaults.indicatorPadding(
                            !folded,
                            PaddingValues(12.dp, 4.dp),
                            PaddingValues(12.dp, 12.dp),
                        ),
                )
            }
        }
    }
    if (missing && !folded)
        Item(
            false,
            { scope.launch { library.pin(item, true) } },
            stringResource(Res.string.pin_page),
            folded,
            beside,
        ) {
            Icon(painterResource(Design.drawable.add), null)
        }
}

/** The name of an icon that stands alone, under the pointer or a long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Named(name: String, on: Boolean = true, content: @Composable (String) -> Unit) =
    TooltipBox(
        TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.End),
        { PlainTooltip { Text(name) } },
        rememberTooltipState(),
        enableUserInput = on,
    ) {
        content(name)
    }

/** A right click offers to take the pin away. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Unpinnable(
    onUnpin: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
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
        content()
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
