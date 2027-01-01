package org.vehicoule.app.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Engine
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.LibraryPage
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.rememberActions
import org.vehicoule.app.player.LargePlayerPlace
import org.vehicoule.app.player.PaneWidth
import org.vehicoule.app.player.PlayerPane
import org.vehicoule.app.player.SmallPlayerPlace
import org.vehicoule.app.player.rememberGrowth
import org.vehicoule.app.player.shown
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.back
import org.vehicoule.app.res.explore
import org.vehicoule.app.res.forward
import org.vehicoule.app.res.home
import org.vehicoule.app.res.library
import org.vehicoule.app.res.search
import org.vehicoule.app.res.settings
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.PaneShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.res.book_library
import org.vehicoule.design.res.book_library_on
import org.vehicoule.design.res.explore
import org.vehicoule.design.res.explore_on
import org.vehicoule.design.res.forward
import org.vehicoule.design.res.home
import org.vehicoule.design.res.home_on
import org.vehicoule.design.res.music_library
import org.vehicoule.design.res.music_library_on
import org.vehicoule.design.res.search
import org.vehicoule.design.res.settings
import org.vehicoule.design.res.video_library
import org.vehicoule.design.res.video_library_on
import org.vehicoule.design.trim

internal const val SETTINGS = "settings"
internal const val SEARCH = "search"

internal val Tab.title: StringResource
    get() =
        when (this) {
            Tab.HOME -> Res.string.home
            Tab.EXPLORE -> Res.string.explore
            Tab.LIBRARY -> Res.string.library
        }

/** Filled when it is [on]. */
internal fun Tab.icon(universe: Universe, on: Boolean): DrawableResource =
    with(Design.drawable) {
        when (this@icon) {
            Tab.HOME -> if (on) home_on else home
            Tab.EXPLORE -> if (on) explore_on else explore
            Tab.LIBRARY ->
                when (universe) {
                    Universe.MUSIC -> if (on) music_library_on else music_library
                    Universe.VIDEO -> if (on) video_library_on else video_library
                    Universe.BOOKS -> if (on) book_library_on else book_library
                }
        }
    }

/** What stays around every page. [bar] is the height of the window's own buttons on the Mac. */
@Composable
internal fun Shell(
    engine: Engine,
    places: Places,
    bar: Dp,
    onTests: () -> Unit,
    onImage: (Boolean) -> Unit,
) {
    val saying = remember { Saying() }
    val actions =
        rememberActions(engine, places) { what, then ->
            saying.say(getString(what), then?.let { getString(it) })
        }
    val growth = rememberGrowth(engine.player, saying)
    val image = places.overImage
    var folded by rememberSaveable { mutableStateOf(false) }
    var playerFolded by rememberSaveable { mutableStateOf(false) }
    val plays by
        remember(engine) { engine.player.state.map { it.shown != null }.distinctUntilChanged() }
            .collectAsState(false)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim),
    ) {
        // A bar at the bottom is not for a computer.
        val wide = maxWidth >= 600.dp || bar > 0.dp
        val narrow = maxWidth < 400.dp || LocalDensity.current.fontScale > 1.2f
        // A phone on its side is wide, but the sidebar would take a third of what it shows.
        val roomy = maxWidth >= 840.dp && maxHeight >= 480.dp
        // Elsewhere than on a phone, the page starts under the clock.
        val large = growth.large && !roomy
        // The page keeps enough room between the two sides.
        val beside = if (roomy && plays && !playerFolded) PaneWidth else 0.dp
        val unfolds = roomy && maxWidth - beside >= 720.dp
        LaunchedEffect(roomy) { if (roomy) growth.close() }
        val dark = image && !wide || large
        LaunchedEffect(dark) { onImage(dark) }
        CompositionLocalProvider(
            LocalFrame provides Frame(wide, narrow, bar),
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalActions provides actions,
        ) {
            // Under the large player, nothing is for a screen reader.
            Column(if (large) Modifier.clearAndSetSemantics {} else Modifier) {
                Row(Modifier.weight(1f)) {
                    if (wide)
                        Sidebar(
                            places,
                            engine.library,
                            folded || !unfolds,
                            if (unfolds) ({ folded = !folded }) else null,
                        )
                    // The same place in the tree whatever the width: a window made narrower keeps
                    // its page as it is.
                    Column(Modifier.weight(1f)) {
                        Box(
                            if (wide) Modifier.weight(1f).pane(bar, last = roomy || !plays)
                            else Modifier.weight(1f).consumeBars(),
                        ) {
                            Pages(places, onTests)
                            if (wide)
                                CompositionLocalProvider(LocalOverImage provides image) {
                                    AbovePages(places)
                                }
                            if (!large) Said(saying, Modifier.align(Alignment.BottomCenter))
                        }
                        if (!roomy)
                            SmallPlayerPlace(
                                growth,
                                engine.player,
                                if (wide) Modifier.lowest()
                                else Modifier.background(MaterialTheme.colorScheme.surface),
                            )
                    }
                    if (roomy)
                        PlayerPane(
                            engine.player,
                            playerFolded,
                            { playerFolded = !playerFolded },
                            Modifier.pane(bar),
                        )
                }
                if (!wide) Bar(places)
            }
            if (!roomy) LargePlayerPlace(growth, engine.player) { Said(saying, it) }
        }
    }
}

@Composable
private fun Said(saying: Saying, modifier: Modifier) =
    SnackbarHost(saying.host, modifier) { Snackbar(it, shape = MaterialTheme.shapes.large) }

/** Under the page, when it is not the page that ends the window. */
@Composable
private fun Modifier.lowest() =
    windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom),
        )
        .padding(bottom = 8.dp)

/** Where the pages are, inside the window. [last] when nothing is under them. */
@Composable
private fun Modifier.pane(bar: Dp, last: Boolean = true): Modifier {
    val sides =
        WindowInsetsSides.End + if (last) WindowInsetsSides.Vertical else WindowInsetsSides.Top
    // The Mac window has small corners, the screen of a tablet or a phone has large ones.
    val shape = if (bar > 0.dp) PaneShape else MaterialTheme.shapes.extraLarge
    return windowInsetsPadding(WindowInsets.safeDrawing.only(sides))
        .padding(top = 8.dp, end = 8.dp, bottom = 8.dp)
        .trim(shape, MaterialTheme.colorScheme.surfaceDim)
}

/** The bar under the page already leaves room for the system's. */
@Composable
private fun Modifier.consumeBars() =
    consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))

@Composable
private fun Pages(places: Places, onTests: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val slides = !LocalFrame.current.wide
    // One list for the pages of every tab: a page forgets its state only once it is closed.
    val entries =
        rememberDecoratedNavEntries<Any>(
            listOf(Root) + places.all,
            listOf(rememberSaveableStateHolderNavEntryDecorator()),
        ) { key ->
            NavEntry(key, "$key") {
                if (key is Opened) OpenPage(places, key, onTests) else TabPages(places)
            }
        }
    val here = places.pages.mapTo(mutableSetOf<Any>(Root.toString())) { "$it" }
    // No bounce: past its end, a page would show what is behind its edge.
    val move = motion.defaultEffectsSpec<IntOffset>()
    val fade = motion.defaultEffectsSpec<Float>()
    // Only a tab is left: this back goes home.
    NavigationBackHandler(
        rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = places.pages.isEmpty() && places.tab != Tab.HOME,
        onBackCompleted = { places.back() },
    )
    NavDisplay(
        entries.filter { it.contentKey in here },
        Modifier.fillMaxSize().clipToBounds(),
        transitionSpec = {
            if (slides && places.slides)
                slideIntoContainer(SlideDirection.Start, move) togetherWith
                    slideOutOfContainer(SlideDirection.Start, move) { it / 4 }
            // Over the page that stays: what they share does not flicker.
            else fadeIn(fade) togetherWith ExitTransition.KeepUntilTransitionsFinished
        },
        popTransitionSpec = {
            if (slides && places.slides) closing(move)
            else EnterTransition.None togetherWith fadeOut(fade)
        },
        // The finger leads: the page goes as far as it does. The official spring would run ahead.
        predictivePopTransitionSpec = { closing(tween(easing = LinearEasing)) },
        onBack = { places.back() },
    )
}

private fun AnimatedContentTransitionScope<*>.closing(move: FiniteAnimationSpec<IntOffset>) =
    slideIntoContainer(SlideDirection.End, move) { it / 4 } togetherWith
        slideOutOfContainer(SlideDirection.End, move)

/** The page under all the others: the tab itself. */
private data object Root

/** On a phone the universes stay in place above the tabs, and move as official buttons do. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabPages(places: Places) {
    val frame = LocalFrame.current
    val grey = MaterialTheme.colorScheme.surfaceDim
    Column(Modifier.fillMaxSize().background(grey)) {
        if (!frame.wide)
            TopAppBar(
                { Universes(places) },
                Modifier.padding(top = frame.bar),
                actions = {
                    Row(
                        Modifier.padding(end = 12.dp),
                        Arrangement.spacedBy(Joined.space),
                    ) {
                        Tool(0, Design.drawable.search, Res.string.search) { places.open(SEARCH) }
                        Tool(1, Design.drawable.settings, Res.string.settings) {
                            places.open(SETTINGS)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(grey),
            )
        val states = rememberSaveableStateHolder()
        val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        Box(if (frame.wide) Modifier else Modifier.sheet()) {
            AnimatedContent(
                places.universe to places.tab,
                transitionSpec = {
                    fadeIn(fade) togetherWith ExitTransition.KeepUntilTransitionsFinished
                },
            ) { (universe, tab) ->
                states.SaveableStateProvider("$universe $tab") {
                    if (universe == Universe.MUSIC && tab == Tab.LIBRARY) LibraryPage()
                    else DemoTab(places, universe, tab)
                }
            }
        }
    }
}

/**
 * Actions that go together are joined, as on the boards: [index] is the place of this one among
 * [count]. Its name comes under it. [on] when it is a state, like a heart.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Tool(
    index: Int,
    icon: DrawableResource,
    name: StringResource,
    enabled: Boolean = true,
    count: Int = 2,
    on: Boolean? = null,
    onClick: () -> Unit,
) =
    Named(stringResource(name), under = true) {
        FilledTonalIconButton(
            onClick,
            Joined.icon(index, count),
            // As wide as a finger needs: the room added around a narrower one would part them.
            Modifier.minimumInteractiveComponentSize().size(48.dp, 40.dp).semantics {
                if (on != null) toggleableState = ToggleableState(on)
            },
            enabled = enabled,
            colors = aboveColors(on == true),
        ) {
            Icon(painterResource(icon), it)
        }
    }

/**
 * The controls lie on a large image: they are black then, and what is chosen is white. In both
 * themes, because the image is dark in both.
 */
internal val LocalOverImage = compositionLocalOf { false }

/** Of the quiet buttons above a page. */
@Composable
internal fun aboveColors(on: Boolean = false) =
    with(MaterialTheme.colorScheme) {
        if (LocalOverImage.current)
            IconButtonDefaults.filledTonalIconButtonColors(
                if (on) Color.White else Color.Black,
                if (on) Color.Black else Color.White,
            )
        else IconButtonDefaults.filledTonalIconButtonColors(surface, onSurface)
    }

/** Above every page of a computer: where it goes, then what is shown, then search. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AbovePages(places: Places) =
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Side).height(Above),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Joined.space)) {
            Tool(0, Design.drawable.back, Res.string.back, places.pages.isNotEmpty()) {
                places.close()
            }
            Tool(1, Design.drawable.forward, Res.string.forward, places.canGoForward) {
                places.forward()
            }
        }
        Universes(places)
        SearchButton({ places.open(SEARCH) }, Modifier.weight(1f))
    }

/** At the end of its place. The shortcut is said when there is room for it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SearchButton(onClick: () -> Unit, modifier: Modifier) =
    BoxWithConstraints(modifier, Alignment.CenterEnd) {
        val room = maxWidth >= 220.dp
        FilledTonalButton(
            onClick,
            Controls.button(),
            if (room) Modifier.width(220.dp) else Modifier,
            colors =
                with(aboveColors()) {
                    ButtonDefaults.filledTonalButtonColors(containerColor, contentColor)
                },
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) {
            Icon(painterResource(Design.drawable.search), null, Modifier.size(20.dp))
            Text(
                stringResource(Res.string.search),
                Modifier.padding(start = 8.dp).then(if (room) Modifier.weight(1f) else Modifier),
                maxLines = 1,
            )
            if (room) Text("⌘ K", Modifier.alpha(0.7f))
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Bar(places: Places) =
    ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        Tab.entries.forEach { tab ->
            val on = tab == places.tab
            ShortNavigationBarItem(
                on,
                { places.choose(tab) },
                {
                    Icon(
                        painterResource(tab.icon(places.universe, on)),
                        stringResource(tab.title),
                    )
                },
                label = null,
            )
        }
    }
