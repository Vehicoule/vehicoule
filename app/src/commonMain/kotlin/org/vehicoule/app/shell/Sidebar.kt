package org.vehicoule.app.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.app.lists.Covers
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.iconOf
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.fold
import org.vehicoule.app.res.pin_page
import org.vehicoule.app.res.pinned
import org.vehicoule.app.res.settings
import org.vehicoule.app.res.unfold
import org.vehicoule.app.res.unpin
import org.vehicoule.app.settings.SETTINGS
import org.vehicoule.design.Controls
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.menu
import org.vehicoule.design.res.menu_open
import org.vehicoule.design.res.settings

// The official width. The three buttons of a Mac window are in its middle, over the icons.
private val Folded = 96.dp
private val Open = 240.dp

// Around the mark of a line, as the official item does, and inside it before its icon: together
// they keep every icon in the
// middle of the folded rail, open or not.
private val Margin = 20.dp
private val Start = 16.dp

/** What is left for a name, once the icon and the official space after it are placed. */
private val NameWidth = Open - Margin * 2 - Start * 2 - 24.dp - 8.dp

/**
 * The official rail with its official lines, folded as the owner chose: icons alone, and nothing
 * moves but the width. The names fade. [onFold] is null when the window is too narrow to open it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Sidebar(places: Places, library: Library, folded: Boolean, onFold: (() -> Unit)?) {
    val known by
        remember(library, places.universe) { library.pins(places.universe) }.collectAsState(null)
    val pins = known.orEmpty()
    val actions = LocalActions.current
    val opened = places.pages.lastOrNull()
    val page = opened?.page
    // Read while measuring and drawing only: folding composes nothing again.
    val open =
        animateFloatAsState(
            if (folded) 0f else 1f,
            MaterialTheme.motionScheme.defaultSpatialSpec(),
        )
    WideNavigationRail(
        // Beside what the camera of a phone on its side takes, not with it.
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
            .width { lerp(Folded, Open, open.value) }
            .clipToBounds(),
        colors = WideNavigationRailDefaults.colors(containerColor = Color.Transparent),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical),
        contentPadding =
            PaddingValues(
                top = if (LocalFrame.current.bar > 0.dp) 52.dp else 8.dp,
                bottom = 12.dp,
            ),
    ) {
        // One column, because the pins scroll: the rail itself never does.
        Column(Modifier.fillMaxSize()) {
            if (onFold != null) Menu(folded, onFold)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                Arrangement.spacedBy(4.dp),
            ) {
                val settings = page?.startsWith(SETTINGS) == true
                Tab.entries.forEach { tab ->
                    val on = tab == places.tab && !settings && pins.none { it.page == page }
                    Line(on, { places.choose(tab) }, stringResource(tab.title), folded, open) {
                        Icon(painterResource(tab.icon(places.universe, on)), null)
                    }
                }
                val pin = pinnable(opened)
                val missing = pin != null && known != null && pins.none { it.page == page }
                if (pins.isNotEmpty() || missing) PinnedTitle(open)
                for (pinned in pins) key(pinned.page) {
                    val unpin = stringResource(Res.string.unpin)
                    Unpinnable({ actions.unpin(pinned) }) {
                        Line(
                            pinned.page == page,
                            { places.open(pinned) },
                            pinned.title,
                            folded,
                            open,
                            // For who has no right click. The page of it has a menu too.
                            Modifier.semantics {
                                customActions =
                                    listOf(
                                        CustomAccessibilityAction(unpin) {
                                            actions.unpin(pinned)
                                            true
                                        },
                                    )
                            },
                        ) {
                            // Larger than an icon, in the room of one: the names stay in line.
                            Covers(
                                pinned.covers,
                                if (pinned.round) CircleShape else MaterialTheme.shapes.small,
                                Modifier.requiredSize(28.dp),
                                iconOf(Kind.PERSON.takeIf { pinned.round }),
                            )
                        }
                    }
                }
                if (missing)
                    Line(
                        false,
                        { actions.pin() },
                        stringResource(Res.string.pin_page),
                        folded,
                        open,
                    ) {
                        Icon(painterResource(Design.drawable.add), null)
                    }
            }
            Line(
                page?.startsWith(SETTINGS) == true,
                places::settings,
                stringResource(Res.string.settings),
                folded,
                open,
            ) {
                Icon(painterResource(Design.drawable.settings), null)
            }
        }
    }
}

/** A width that is only measured again when it changes. */
private fun Modifier.width(of: () -> Dp) = layout { measurable, constraints ->
    val width = constraints.constrainWidth(of().roundToPx())
    val placed = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(width, placed.height) { placed.placeRelative(0, 0) }
}

/** Over the icons of the rail. It says what it does, and never moves. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Menu(folded: Boolean, onFold: () -> Unit) =
    Box(Modifier.padding(start = Folded / 2 - 24.dp, bottom = 8.dp)) {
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

/**
 * An official line of the rail, always the wide one. Its mark is as wide as the rail, so it becomes
 * a circle around the icon when the rail folds. Its name then comes under the pointer.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Line(
    selected: Boolean,
    onClick: () -> Unit,
    name: String,
    folded: Boolean,
    open: State<Float>,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) =
    Named(name, folded) {
        WideNavigationRailItem(
            selected,
            onClick,
            { Box(Modifier.size(24.dp), Alignment.Center) { icon() } },
            {
                Box(
                    Modifier.width { NameWidth * open.value.coerceAtLeast(0f) }
                        .clipToBounds()
                        .graphicsLayer { alpha = open.value.coerceIn(0f, 1f) },
                ) {
                    Text(
                        name,
                        // Its own width does not change, or its end would be cut again and again.
                        Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                            .width(NameWidth)
                            .then(if (folded) Modifier.clearAndSetSemantics {} else Modifier),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                    )
                }
            },
            // Folded, the name has no width left: a screen reader would not find it.
            modifier = if (folded) modifier.semantics { contentDescription = name } else modifier,
            railExpanded = true,
            indicatorPadding = remember(open) { MarkPadding(open) },
        )
    }

/** Folded, the official space after the icon already makes half of the end of the mark. */
private class MarkPadding(private val open: State<Float>) : PaddingValues {
    private val end
        get() = lerp(Start - 8.dp, Start, open.value.coerceIn(0f, 1f))

    override fun calculateLeftPadding(layoutDirection: LayoutDirection) =
        if (layoutDirection == LayoutDirection.Ltr) Start else end

    override fun calculateRightPadding(layoutDirection: LayoutDirection) =
        if (layoutDirection == LayoutDirection.Ltr) end else Start

    override fun calculateTopPadding() = 16.dp

    override fun calculateBottomPadding() = 16.dp
}

/**
 * Folded, a line takes its place, as on the boards: what is under it does not move. One is gone
 * before the other comes, or the line would strike the word out.
 */
@Composable
private fun PinnedTitle(open: State<Float>) =
    Box(Modifier.fillMaxWidth().height(32.dp), Alignment.CenterStart) {
        HorizontalDivider(
            Modifier.padding(horizontal = Margin).width(Folded - Margin * 2).graphicsLayer {
                alpha = (1 - open.value * 2).coerceIn(0f, 1f)
            },
            color = MaterialTheme.colorScheme.outline,
        )
        Text(
            stringResource(Res.string.pinned),
            Modifier.padding(start = Margin + Start)
                .graphicsLayer { alpha = (open.value * 2 - 1).coerceIn(0f, 1f) }
                .semantics { heading() },
            MaterialTheme.colorScheme.onSurfaceVariant,
            softWrap = false,
            style = MaterialTheme.typography.labelMedium,
        )
    }

/**
 * False while what the buttons are on moves with the finger: staying on one is not asking its name.
 */
internal val LocalNames = compositionLocalOf { true }

/** The name of an icon that stands alone, under the pointer or a long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Named(
    name: String,
    on: Boolean = true,
    under: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable (String) -> Unit,
) =
    TooltipBox(
        TooltipDefaults.rememberTooltipPositionProvider(
            if (under) TooltipAnchorPosition.Below else TooltipAnchorPosition.End,
        ),
        { PlainTooltip { Text(name) } },
        rememberTooltipState(),
        modifier,
        enableUserInput = on && LocalNames.current,
    ) {
        content(name)
    }

/** The same for what each row has: only where there is a pointer, a finger knows them already. */
@Composable
internal fun Hinted(name: String, content: @Composable (String) -> Unit) =
    if (LocalFrame.current.wide) Named(name, under = true, content = content) else content(name)

@Composable
internal fun Modifier.onRightClick(what: () -> Unit): Modifier {
    if (!LocalFrame.current.wide) return this
    val latest by rememberUpdatedState(what)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    latest()
                }
            }
        }
    }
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
    Box(modifier.onRightClick { open = true }) {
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
