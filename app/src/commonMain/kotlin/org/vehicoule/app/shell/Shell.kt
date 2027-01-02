package org.vehicoule.app.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import kotlin.random.Random
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Ability
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.api.Universe
import org.vehicoule.app.browse.ExplorePage
import org.vehicoule.app.browse.HomePage
import org.vehicoule.app.lists.Actions
import org.vehicoule.app.lists.Arrivals
import org.vehicoule.app.lists.LibraryPage
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.pictures.LocalPictures
import org.vehicoule.app.pictures.Pictures
import org.vehicoule.app.player.CorrectLyrics
import org.vehicoule.app.player.FoldedWidth
import org.vehicoule.app.player.LargePlayerPlace
import org.vehicoule.app.player.LyricsPage
import org.vehicoule.app.player.PaneWidth
import org.vehicoule.app.player.PlayerPane
import org.vehicoule.app.player.SayProblems
import org.vehicoule.app.player.SmallPlayerPlace
import org.vehicoule.app.player.Sung
import org.vehicoule.app.player.rememberGrowth
import org.vehicoule.app.player.rememberSung
import org.vehicoule.app.player.shown
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.back
import org.vehicoule.app.res.explore
import org.vehicoule.app.res.home
import org.vehicoule.app.res.library
import org.vehicoule.app.res.search
import org.vehicoule.app.res.settings
import org.vehicoule.app.settings.SETTINGS
import org.vehicoule.app.settings.WelcomePage
import org.vehicoule.design.Joined
import org.vehicoule.design.PaneShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.res.book_library
import org.vehicoule.design.res.book_library_on
import org.vehicoule.design.res.explore
import org.vehicoule.design.res.explore_on
import org.vehicoule.design.res.home
import org.vehicoule.design.res.home_on
import org.vehicoule.design.res.music_library
import org.vehicoule.design.res.music_library_on
import org.vehicoule.design.res.search
import org.vehicoule.design.res.settings
import org.vehicoule.design.res.video_library
import org.vehicoule.design.res.video_library_on
import org.vehicoule.design.trim

internal const val SEARCH = "search "

/** Each one is a page of its own, with its words. */
internal fun newSearch() = "$SEARCH${Random.nextInt(Int.MAX_VALUE)}"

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
    pictures: Pictures,
    actions: Actions,
    saying: Saying,
    bar: Dp,
    onImage: (Boolean) -> Unit,
) {
    val places = actions.places
    val growth = rememberGrowth(engine.player, saying)
    val image = places.overImage
    val settings by engine.settings.values.collectAsState()
    val folded = settings.sidebarFolded
    // Decided once: it is not over as soon as the first of several plugins is there.
    var welcomes by rememberSaveable {
        mutableStateOf(
            !engine.settings.values.value.welcomed &&
                engine.plugins.installed.value.isEmpty() &&
                engine.library.folders.value.isEmpty(),
        )
    }
    val paneFolded = settings.playerFolded
    val plays by
        remember(engine) { engine.player.state.map { it.shown != null }.distinctUntilChanged() }
            .collectAsState(engine.player.state.value.shown != null)
    var reads by rememberSaveable { mutableStateOf(false) }
    // What plays next does not open on its lyrics.
    LaunchedEffect(plays) { if (!plays) reads = false }
    val sung = sungHere(engine, reads && plays) { reads = it }
    SayProblems(engine.player, saying)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim),
    ) {
        // A bar at the bottom is not for a computer.
        val wide = maxWidth >= 600.dp || bar > 0.dp
        val scale = LocalDensity.current.fontScale
        val narrow = maxWidth < 400.dp || scale > 1.2f
        val tight = maxWidth < 360.dp * scale
        // A phone on its side is wide, but the sidebar would take a third of what it shows.
        val roomy = maxWidth >= 840.dp && maxHeight >= 480.dp
        // Elsewhere than on a phone, the page starts under the clock.
        val large = growth.large && !roomy
        // The page keeps enough room between the two sides.
        val pane = if (!roomy || !plays) 0.dp else 8.dp + if (paneFolded) FoldedWidth else PaneWidth
        val unfolds = roomy && maxWidth - pane - 8.dp >= 720.dp
        LaunchedEffect(roomy) { if (roomy) growth.close() }
        val dark = image && !wide || large
        LaunchedEffect(dark) { onImage(dark) }
        CompositionLocalProvider(
            LocalFrame provides Frame(wide, narrow, tight, bar),
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalActions provides actions,
            LocalPictures provides pictures,
        ) {
            Arrivals()
            if (welcomes) {
                val done = {
                    actions.set { copy(welcomed = true) }
                    welcomes = false
                }
                // It is there before it is read. Android may also add it by itself, when it
                // stopped the app behind its picker.
                LaunchedEffect(engine) {
                    engine.library.folders.first { it.isNotEmpty() }
                    done()
                }
                WelcomePage(done)
                Box(Modifier.fillMaxSize()) {
                    Said(saying, Modifier.align(Alignment.BottomCenter))
                }
                return@CompositionLocalProvider
            }
            // Under the large player, nothing is for a screen reader.
            Column(if (large) Modifier.clearAndSetSemantics {} else Modifier) {
                Row(Modifier.weight(1f)) {
                    if (wide)
                        Sidebar(
                            places,
                            engine.library,
                            folded || !unfolds,
                            if (unfolds) ({ actions.set { copy(sidebarFolded = !sidebarFolded) } })
                            else null,
                        )
                    // The same place in the tree whatever the width: a window made narrower keeps
                    // its page as it is.
                    Column(Modifier.weight(1f)) {
                        Box(
                            if (wide)
                                Modifier.weight(1f)
                                    .pane(last = roomy || !plays, end = !roomy || !plays)
                            else Modifier.weight(1f).consumeBars(),
                        ) {
                            // Nor is it under the lyrics.
                            val under = roomy && sung?.on == true
                            Box(if (under) Modifier.clearAndSetSemantics {} else Modifier) {
                                Pages(places)
                                if (wide)
                                    CompositionLocalProvider(LocalOverImage provides image) {
                                        AbovePages(places)
                                    }
                            }
                            if (roomy) Reading(places, sung, engine.player)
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
                            sung,
                            paneFolded,
                            { actions.set { copy(playerFolded = !playerFolded) } },
                            Modifier.pane(still),
                        )
                }
                if (!wide) Bar(places)
            }
            if (!roomy) LargePlayerPlace(growth, engine.player, sung) { Said(saying, it) }
            // Elsewhere, it is beside them.
            if (sung?.corrects == true && !roomy) CorrectLyrics(sung)
        }
    }
}

/** Null when nothing installed can find lyrics: their button is not there. */
@Composable
private fun sungHere(engine: Engine, on: Boolean, onChange: (Boolean) -> Unit): Sung? {
    // Not the rest of the state: a pause does not concern the whole window.
    val item by
        remember(engine) { engine.player.state.map { it.shown?.item }.distinctUntilChanged() }
            .collectAsState(engine.player.state.value.shown?.item)
    val able by engine.plugins.abilities.collectAsState()
    val there = Ability.LYRICS in able[item?.universe].orEmpty()
    val sung = rememberSung(engine.online, item, on && there, onChange)
    return sung.takeIf { there }
}

/** The lyrics over the page, until it changes or back is asked for. */
@Composable
private fun Reading(places: Places, sung: Sung?, player: Player) {
    val on = sung?.on == true
    AnimatedVisibility(on, enter = fadeIn(), exit = fadeOut()) {
        if (sung != null)
            // Nothing under it is touched.
            LyricsPage(sung, player, Modifier.fillMaxSize().pointerInput(Unit) {})
    }
    if (sung == null || !on) return
    LaunchedEffect(places) {
        snapshotFlow { places.moves }.drop(1).collect { sung.onChange(false) }
    }
    val close = { if (sung.corrects) sung.onCorrect(false) else sung.onChange(false) }
    Over(places, close)
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None)) { close() }
}

@Composable
private fun Said(saying: Saying, modifier: Modifier) =
    SnackbarHost(saying.host, modifier) { Snackbar(it, shape = MaterialTheme.shapes.large) }

/** What the system keeps of the window, without the keyboard: the player stays under it. */
private val still: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** Under the page, when it is not the page that ends the window. */
@Composable
private fun Modifier.lowest() =
    windowInsetsPadding(
            still.only(WindowInsetsSides.End + WindowInsetsSides.Bottom),
        )
        .padding(bottom = 8.dp)

/** A sheet of the window. [last] when nothing is under it, [end] when nothing is after it. */
@Composable
private fun Modifier.pane(
    insets: WindowInsets = WindowInsets.safeDrawing,
    last: Boolean = true,
    end: Boolean = true,
): Modifier {
    val height = if (last) WindowInsetsSides.Vertical else WindowInsetsSides.Top
    val sides = if (end) height + WindowInsetsSides.End else height
    return windowInsetsPadding(insets.only(sides))
        .padding(top = 8.dp, end = 8.dp, bottom = 8.dp)
        .trim(PaneShape, MaterialTheme.colorScheme.surfaceDim)
        .background(MaterialTheme.colorScheme.surface)
}

/** The bar under the page already leaves room for the system's. */
@Composable
private fun Modifier.consumeBars() =
    consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))

@Composable
private fun Pages(places: Places) {
    val motion = MaterialTheme.motionScheme
    val slides = !LocalFrame.current.wide
    // One list for the pages of every tab: a page forgets its state only once it is closed.
    val entries =
        rememberDecoratedNavEntries<Any>(
            listOf(Root) + places.all,
            listOf(rememberSaveableStateHolderNavEntryDecorator()),
        ) { key ->
            NavEntry(key, "$key") {
                if (key is Opened) OpenPage(places, key) else TabPages(places)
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
    val states = rememberSaveableStateHolder()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            places.universe to places.tab,
            transitionSpec = {
                fadeIn(fade) togetherWith ExitTransition.KeepUntilTransitionsFinished
            },
        ) { (universe, tab) ->
            states.SaveableStateProvider("$universe $tab") {
                when {
                    universe != Universe.MUSIC -> LaterPage(places, universe, tab)
                    tab == Tab.HOME -> HomePage()
                    tab == Tab.EXPLORE -> ExplorePage()
                    else -> UnderBar { LibraryPage() }
                }
            }
        }
        if (!frame.wide)
            CompositionLocalProvider(LocalOverImage provides places.overImage) {
                TopAppBar(
                    { Universes(places) },
                    Modifier.padding(top = frame.bar),
                    actions = {
                        Row(
                            Modifier.padding(end = 12.dp),
                            Arrangement.spacedBy(Joined.space),
                        ) {
                            Tool(0, Design.drawable.search, Res.string.search) {
                                places.seek()
                            }
                            Tool(1, Design.drawable.settings, Res.string.settings) {
                                places.open(SETTINGS)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(Color.Transparent),
                )
            }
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
