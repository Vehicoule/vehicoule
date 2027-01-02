package org.vehicoule.app.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.by
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.play
import org.vehicoule.app.res.player_close
import org.vehicoule.app.res.player_fold
import org.vehicoule.app.shell.LocalNames
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlayProgress
import org.vehicoule.design.PlaySize
import org.vehicoule.design.VehicouleTheme
import org.vehicoule.design.rememberPlayCorner
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.open
import org.vehicoule.design.res.pane_close

/** Of everything but the cover. */
internal val Edge = 16.dp

/** The size of the play button, half of which is under the cover. */
internal val Play = PlaySize.LARGE.container

/**
 * The large player: over everything on a phone, in the pane of a wide window when there is an
 * [onFold]. It is always composed, at its final place, and each of its parts is only moved and
 * faded: opening it starts nothing new. What is above its list follows it, as [Places] says.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LargePlayer(
    growth: Growth,
    near: Near,
    state: PlayerState,
    player: Player,
    sung: Sung?,
    shown: () -> Boolean = growth::seen,
    onFold: (() -> Unit)? = null,
) =
    BoxWithConstraints(Modifier.fillMaxSize().placed { growth.seen }) {
        val pane = onFold != null
        val item = near.current.item
        val swipe = rememberSwipe(player, near)
        val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
        // Not the keyboard: it opens on other pages.
        val system = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        // A pane is already clear of them.
        val inside = if (pane) PaddingValues() else system
        val status = inside.calculateTopPadding()
        // The round corners of a pane are its own: those of the cover are above it.
        val top = if (pane) (-32).dp else status + 64.dp
        // In the middle, and clear of what is cut out of the screen on a side.
        val side =
            max(
                inside.calculateLeftPadding(LayoutDirection.Ltr),
                inside.calculateRightPadding(LayoutDirection.Ltr),
            )
        val width = (maxWidth - side * 2).coerceAtMost(560.dp)
        // Under the clock: the buttons, then the title.
        val strip = status + 84.dp + with(LocalDensity.current) { 28.sp.toDp() }
        // The same, and the line of the artist.
        val least = 76.dp + with(LocalDensity.current) { 56.sp.toDp() }
        // Nearly a square, unless what is under it would not fit.
        val room = maxHeight - top - inside.calculateBottomPadding()
        val image =
            if (pane) min(width, maxHeight * 0.55f) - top
            else
                min(width * 0.94f, room * 0.5f)
                    .coerceAtLeast(max(strip, least))
                    .coerceAtMost(room - StepsHeight)
                    .coerceAtLeast(Play)
        // Two large lines would go up to the buttons.
        val low = image < 170.dp * LocalDensity.current.fontScale
        val corner = rememberPlayCorner(state.playing, PlaySize.LARGE)
        val list = rememberLazyListState()
        val fold = remember(list) { Fold(list) }
        // In a pane, they are beside it.
        val reads = sung?.on == true && !pane
        val lyrics =
            animateFloatAsState(if (reads) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec())
        val lines = rememberLazyListState()
        // Under the lyrics, only the seek bar and its options are left.
        val queued by remember { derivedStateOf { lyrics.value < 1f } }
        val there by remember { derivedStateOf { lyrics.value > 0f } }
        val foot = inside.calculateBottomPadding() + 16.dp
        val high = maxHeight
        val progress = remember { mutableIntStateOf(0) }
        val density = LocalDensity.current
        val deep =
            remember(high, foot, density) {
                {
                    with(density) { (high - foot - StepsHeight).toPx() } - progress.intValue
                }
            }
        val places =
            rememberPlaces(maxWidth, maxHeight, width, top, image, strip, fold, lyrics, deep)
        SideEffect { growth.top = places.sheet.top }
        Settles(fold, places.sheet.top)
        // The next time, it opens as it was the first time.
        LaunchedEffect(growth.seen) {
            if (growth.seen) return@LaunchedEffect
            list.requestScrollToItem(0)
            if (reads) sung.onChange(false)
        }
        // The queue goes back to its start. Where the seek bar did not fit under the cover, as on a
        // phone on its side, it comes up with it: a list draws nothing out of its place.
        LaunchedEffect(reads, places) {
            if (!reads) return@LaunchedEffect
            val over = (places.cover.bottom - deep()).coerceAtLeast(0f)
            list.animateScrollToItem(0, over.roundToInt())
        }
        val steps = with(LocalDensity.current) { StepsHeight.toPx() }
        val rows = rememberUpNext(player, list, above = 3) { places.under + steps }
        Box(
            Modifier.fillMaxSize()
                .then(if (pane) Modifier else Modifier.closes(growth))
                // Nothing under it is touched. Beside it, a touch closes it.
                .pointerInput(growth, places) {
                    detectTapGestures {
                        if (!pane && it.x !in places.sheet.left..places.sheet.right)
                            growth.go(false)
                    }
                }
                .drawPlayer(growth, near, swipe, places, corner, over = !pane, reads = there),
        ) {
            if (!pane) Leaving(growth, item, state, places)
            Box(Modifier.align(Alignment.TopCenter).width(width).fillMaxSize()) {
                val still by remember(growth) { derivedStateOf { growth.part == 1f } }
                val clear = remember(places, steps) { Clear { places.under + steps } }
                CompositionLocalProvider(LocalNames provides still) {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides clear) {
                        LazyColumn(
                            Modifier.fillMaxSize()
                                .graphicsLayer {
                                    translationY = places.cover(growth).bottom - places.under
                                    alpha = late(growth.part)
                                    compositingStrategy = CompositingStrategy.ModulateAlpha
                                }
                                // Nothing passes under the cover and its buttons. The queue goes
                                // away
                                // under the seek bar as the lyrics come.
                                .drawWithContent {
                                    val start = places.under + steps
                                    val end =
                                        lerp(size.height, start + progress.intValue, places.read)
                                    clipRect(top = start, bottom = end) {
                                        this@drawWithContent.drawContent()
                                    }
                                },
                            list,
                            PaddingValues(bottom = foot),
                            userScrollEnabled = !reads,
                        ) {
                            item("cover") { Spacer(Modifier.height(top + image + StepsHeight)) }
                            item("progress") {
                                Progress(
                                    shown,
                                    state,
                                    player,
                                    sung,
                                    reads,
                                    Modifier.onSizeChanged { progress.intValue = it.height }
                                        .padding(horizontal = Edge),
                                )
                            }
                            if (queued) upNext(rows, player)
                        }
                    }
                    val style = linesStyle(large = false)
                    val title = MaterialTheme.typography.headlineMedium
                    // Between the buttons of the cover and where it ends.
                    val over = status + 64.dp
                    val under = with(density) { (high.toPx() - deep()).toDp() }
                    // The title, who made it, and what is around them.
                    val words =
                        with(density) {
                            title.line.toDp() + MaterialTheme.typography.titleMedium.line.toDp()
                        } + 44.dp
                    val two = with(density) { (style.line * 2).toDp() } + 40.dp
                    // On a phone on its side, the title leaves its place to a second line.
                    val tight = there && high - over - under - words < two
                    // Their own finger goes to the same list.
                    fun moved() = places.cover(growth).bottom - places.cover.bottom
                    CompositionLocalProvider(LocalBringIntoViewSpec provides Still) {
                        Box(
                            Modifier.offset(y = top)
                                .fillMaxWidth()
                                .height(image + StepsHeight)
                                .graphicsLayer { translationY = moved() }
                                // Read before the list, although it is over it. After the layer:
                                // what
                                // it would cover without it is left out by TalkBack.
                                .semantics {
                                    isTraversalGroup = true
                                    traversalIndex = -1f
                                }
                                .scrollable(
                                    if (reads) lines else list,
                                    Orientation.Vertical,
                                    reverseDirection = true,
                                ),
                        ) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .height(image)
                                    .changes(swipe, growth, places.cover.width),
                                Alignment.BottomStart,
                            ) {
                                // Those of the next one come once its cover is there.
                                fun shows() =
                                    late(growth.part) *
                                        (1f - abs(swipe.by) * 2.5f).coerceAtLeast(0f)
                                Box(
                                    Modifier.graphicsLayer {
                                        val full = if (tight || !low) gone(places.read) else 1f
                                        alpha = shows() * (1f - short(places.folded)) * full
                                        // The words grow with the cover they are on.
                                        val scale = lerp(0.5f, 1f, growth.part)
                                        scaleX = scale
                                        scaleY = scale
                                        transformOrigin = TransformOrigin(if (ltr) 0f else 1f, 1f)
                                    },
                                ) {
                                    val first = MaterialTheme.typography.displaySmall
                                    Words(
                                        item,
                                        if (low || pane) title else first,
                                        if (low) 1 else 2,
                                    )
                                }
                                // Smaller, it leaves its place to the lyrics.
                                if (there && !low && !tight)
                                    Box(
                                        Modifier.graphicsLayer {
                                            alpha = shows() * come(places.read)
                                        },
                                    ) {
                                        Words(item, title, 1)
                                    }
                                Text(
                                    item.title,
                                    Modifier.padding(
                                            start = Edge,
                                            end = Play + Edge * 2,
                                            bottom = 14.dp,
                                        )
                                        .graphicsLayer {
                                            alpha = shows() * short(places.folded)
                                        }
                                        .clearAndSetSemantics {},
                                    Color.White,
                                    overflow = TextOverflow.Ellipsis,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.titleLargeEmphasized,
                                )
                            }
                            Steps(
                                player,
                                Modifier.offset(y = image + 12.dp).graphicsLayer {
                                    alpha = late(growth.part)
                                },
                            )
                            Above(
                                item,
                                onFold,
                                { growth.go(false) },
                                { (places.top / places.sheet.top).coerceIn(0f, 1f) },
                                Modifier.graphicsLayer {
                                        // Under the clock, even when the cover goes up behind it.
                                        val here =
                                            places.cover(growth).top.coerceAtLeast(status.toPx())
                                        translationY = here - places.cover.top - moved()
                                        alpha = late(growth.part)
                                    }
                                    // After the layer: TalkBack leaves out what it finds off the
                                    // screen.
                                    .semantics {
                                        isTraversalGroup = true
                                        traversalIndex = -1f
                                    },
                            )
                            PlayButton(
                                state.playing,
                                { if (it) player.resume() else player.pause() },
                                stringResource(Res.string.play),
                                corner,
                                Modifier.align(Alignment.TopEnd)
                                    .padding(end = Edge)
                                    .offset(y = image - Play / 2)
                                    .graphicsLayer {
                                        val now = places.play(growth)
                                        translationX = now.x - places.play.x
                                        translationY = now.y - places.play.y - moved()
                                        val scale =
                                            if (pane) 1f
                                            else
                                                lerp(
                                                    growth.play.width / Play.toPx(),
                                                    1f,
                                                    growth.part,
                                                )
                                        scaleX = scale
                                        scaleY = scale
                                    },
                            )
                        }
                    }
                    // Over the cover, whose own finger would take theirs.
                    if (there && sung != null)
                        VehicouleTheme(dark = true) {
                            CompositionLocalProvider(
                                LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                            ) {
                                SungLines(
                                    sung,
                                    state.clock,
                                    player,
                                    lines,
                                    style,
                                    PaddingValues(
                                        start = Edge,
                                        end = if (tight) Play + Edge * 2 else Edge,
                                        bottom = 16.dp,
                                    ),
                                    Modifier.padding(
                                            top = over,
                                            bottom = under + if (tight) 12.dp else words,
                                        )
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            translationY =
                                                places.cover(growth).bottom - places.bottom
                                            alpha = late(growth.part) * come(places.read)
                                            compositingStrategy = CompositingStrategy.ModulateAlpha
                                        },
                                )
                            }
                        }
                }
            }
            // Over the list, which is as high as the screen: above the sheet, a touch closes it.
            if (!pane)
                Box(
                    Modifier.fillMaxWidth()
                        .height(top)
                        .graphicsLayer { translationY = places.top - places.sheet.top }
                        .pointerInput(growth) { detectTapGestures { growth.go(false) } },
                )
        }
    }

/** What takes the focus comes out from under the cover, which hides the [top] of the list. */
private class Clear(private val top: () -> Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val over = offset - top()
        val under = offset + size - containerSize
        return when {
            over < 0f -> over
            under > 0f -> minOf(under, over)
            else -> 0f
        }
    }
}

/**
 * What is on the cover and under it is always seen. Without this, a button that takes the focus as
 * it is clicked moves the sheet, and the click is lost.
 */
private object Still : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/**
 * What only belongs to the small player, while it leaves: its words, and the ring around play. Only
 * seen, and gone before the cover has grown over it.
 */
@Composable
private fun Leaving(
    growth: Growth,
    item: Item,
    state: PlayerState,
    places: Places,
) =
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
        fun gone() = (1f - growth.part * 7).coerceAtLeast(0f)
        SmallWords(
            item,
            Modifier.at { growth.words }
                .graphicsLayer {
                    translationY = places.sheet(growth).top - growth.bar.top
                    alpha = gone()
                },
        ) {
            Box(Modifier.size(48.dp), Alignment.Center) {
                val liked = item.id in LocalActions.current.marks.liked
                Icon(
                    painterResource(if (liked) Design.drawable.heart_on else Design.drawable.heart),
                    null,
                )
            }
        }
        val small = rememberPlayCorner(state.playing, PlaySize.MEDIUM)
        PlayProgress(
            small,
            playing = false,
            // Drawn again while it moves: it is where it was when the large one closes.
            { if (gone() > 0f) state.part else 0f },
            Modifier.align(AbsoluteAlignment.TopLeft).graphicsLayer {
                val now = places.play(growth)
                translationX = now.x - size.width / 2
                translationY = now.y - size.height / 2
                alpha = gone()
            },
        ) {}
    }

/** At this place of the window, which is only read when placing. */
private fun Modifier.at(place: () -> Rect) = layout { measurable, constraints ->
    val it = place()
    val placed =
        measurable.measure(Constraints.fixed(it.width.roundToInt(), it.height.roundToInt()))
    layout(constraints.maxWidth, constraints.maxHeight) {
        placed.place(it.left.roundToInt(), it.top.roundToInt())
    }
}

/** How high one line is. */
private val TextStyle.line
    get() = if (lineHeight.isEm) fontSize * lineHeight.value else lineHeight

/** What only belongs to the large player comes in the last part of the way. */
private fun late(part: Float) = ((part - 0.45f) / 0.55f).coerceIn(0f, 1f)

/** With the lyrics, what was on the cover leaves before they come. */
private fun gone(read: Float) = (1f - read * 2).coerceAtLeast(0f)

private fun come(read: Float) = (read * 2 - 1f).coerceAtLeast(0f)

/** One title takes the place of the other as the cover folds: there is always one. */
private fun short(folded: Float) = ((folded - 0.35f) / 0.15f).coerceIn(0f, 1f)

/** Measured all the time, so that it is ready, but there only when it is [seen]. */
private fun Modifier.placed(seen: () -> Boolean) = layout { measurable, constraints ->
    val it = measurable.measure(constraints)
    layout(it.width, it.height) { if (seen()) it.place(0, 0) }
}

/** On the top of the cover. [handle] is how much of the handle of a sheet is there. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Above(
    item: Item,
    onFold: (() -> Unit)?,
    onClose: () -> Unit,
    handle: () -> Float,
    modifier: Modifier,
) =
    Box(modifier.fillMaxWidth()) {
        if (onFold != null)
            // On the line of the buttons above the page.
            Box(Modifier.offset(y = (-4).dp)) {
                OnCover(item, Design.drawable.pane_close, Res.string.player_fold, onFold)
            }
        else {
            BottomSheetDefaults.DragHandle(
                Modifier.align(Alignment.TopCenter)
                    .offset(y = (-14).dp)
                    .graphicsLayer {
                        alpha = handle()
                    }
                    // It says what the button beside it says.
                    .clearAndSetSemantics {},
                color = Color.White,
            )
            OnCover(item, Design.drawable.open, Res.string.player_close, onClose)
        }
    }
