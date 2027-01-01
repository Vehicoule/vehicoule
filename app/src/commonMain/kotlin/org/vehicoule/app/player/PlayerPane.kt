package org.vehicoule.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.app.demo.DemoBlur
import org.vehicoule.app.demo.DemoCover
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.by
import org.vehicoule.app.lists.shade
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.like
import org.vehicoule.app.res.next
import org.vehicoule.app.res.play
import org.vehicoule.app.res.player_fold
import org.vehicoule.app.res.player_unfold
import org.vehicoule.app.res.previous
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.design.Joined
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlayProgress
import org.vehicoule.design.PlaySize
import org.vehicoule.design.rememberCoverCut
import org.vehicoule.design.rememberPlayCorner
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.next
import org.vehicoule.design.res.pane_close
import org.vehicoule.design.res.pane_open
import org.vehicoule.design.res.previous
import org.vehicoule.design.trim

internal val PaneWidth = 312.dp
internal val FoldedWidth = 112.dp

/**
 * The player of a wide window, beside the page, open or folded. [pane] is the sheet it is on. Its
 * two forms are ready all the time, each at its own width: folding it only moves and fades them.
 */
@Composable
internal fun PlayerPane(player: Player, folded: Boolean, onFold: () -> Unit, pane: Modifier) {
    val state by player.state.collectAsState()
    val motion = MaterialTheme.motionScheme
    val open = animateFloatAsState(if (folded) 0f else 1f, motion.defaultSpatialSpec())
    AnimatedVisibility(
        // Nothing plays: the page has all the room.
        state.shown != null,
        enter = expandHorizontally(motion.defaultSpatialSpec()) + fadeIn(),
        exit = ExitTransition.None,
    ) {
        val item = state.shown?.item ?: return@AnimatedVisibility
        Layout(
            {
                val opened by remember { derivedStateOf { open.value > 0f } }
                Column(Modifier.graphicsLayer { alpha = open.value.coerceIn(0f, 1f) }) {
                    OpenPlayer(item, state, player, { opened }, onFold)
                }
                Column(Modifier.graphicsLayer { alpha = 1f - open.value.coerceIn(0f, 1f) }) {
                    FoldedPlayer(item, state, player, folded, onFold)
                }
            },
            pane.background(MaterialTheme.colorScheme.surface).clipToBounds(),
        ) { (large, small), constraints ->
            val height = constraints.maxHeight
            val wide = large.measure(Constraints.fixed(PaneWidth.roundToPx(), height))
            val narrow = small.measure(Constraints.fixed(FoldedWidth.roundToPx(), height))
            val part = open.value
            layout(lerp(narrow.width, wide.width, part).coerceAtLeast(0), height) {
                if (part > 0f) wide.placeRelative(0, 0)
                if (part < 1f) narrow.placeRelative(0, 0)
            }
        }
    }
}

@Composable
private fun OpenPlayer(
    item: Item,
    state: PlayerState,
    player: Player,
    seen: () -> Boolean,
    onFold: () -> Unit,
) {
    val corner = rememberPlayCorner(state.playing, PlaySize.LARGE)
    Box(Modifier.squareOver(200.dp), Alignment.BottomStart) {
        DemoCover(
            item.cover,
            RectangleShape,
            Modifier.matchParentSize()
                .trim(rememberCoverCut(corner, Edge), MaterialTheme.colorScheme.surface)
                .shade(0.35f),
        )
        // On the line of the buttons above the page.
        Box(Modifier.align(Alignment.TopStart).offset(y = (-4).dp)) {
            OnCover(item, Design.drawable.pane_close, Res.string.player_fold, onFold)
        }
        Words(item, MaterialTheme.typography.headlineMedium)
        PlayButton(
            state.playing,
            { if (it) player.resume() else player.pause() },
            stringResource(Res.string.play),
            corner,
            Modifier.align(Alignment.BottomEnd).padding(end = Edge).offset(y = Play / 2),
        )
    }
    Controls(seen, state, player, Modifier.padding(top = 4.dp))
}

/** The whole cover, its own colours under it, and the title written along it. */
@Composable
private fun ColumnScope.FoldedPlayer(
    item: Item,
    state: PlayerState,
    player: Player,
    seen: Boolean,
    onFold: () -> Unit,
) {
    val corner = rememberPlayCorner(state.playing, PlaySize.MEDIUM)
    Box(Modifier.fillMaxWidth().weight(1f)) {
        Box(
            Modifier.fillMaxSize()
                .trim(
                    rememberCoverCut(corner, null, gap = 11.dp, foot = 7.dp),
                    MaterialTheme.colorScheme.surface,
                ),
        ) {
            DemoBlur(item.cover, Modifier.fillMaxSize().shade(0.1f))
            DemoCover(
                item.cover,
                RectangleShape,
                Modifier.fillMaxWidth().aspectRatio(1f).melting(),
            )
        }
        Along(item, Modifier.fillMaxSize().padding(top = FoldedWidth + 12.dp, bottom = 48.dp))
        PlayProgress(
            corner,
            state.playing && seen,
            { state.part },
            Modifier.align(Alignment.BottomCenter).offset(y = 36.dp),
        ) {
            PlayButton(
                state.playing,
                { if (it) player.resume() else player.pause() },
                stringResource(Res.string.play),
                corner,
            )
        }
    }
    val actions = LocalActions.current
    val liked = item.id in actions.marks.liked
    // No finger on a computer: the four of them are close to each other.
    val least =
        if (LocalFrame.current.bar > 0.dp) Dp.Unspecified
        else LocalMinimumInteractiveComponentSize.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides least) {
        Column(
            Modifier.padding(start = 10.dp, top = 46.dp, end = 10.dp, bottom = 10.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            Forwards {
                Row(horizontalArrangement = Arrangement.spacedBy(Joined.space)) {
                    val one = Modifier.weight(1f)
                    Step(0, Design.drawable.previous, stringResource(Res.string.previous), one) {
                        player.previous()
                    }
                    Step(1, Design.drawable.next, stringResource(Res.string.next), one) {
                        player.next()
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Joined.space)) {
                val one = Modifier.weight(1f)
                Step(
                    0,
                    if (liked) Design.drawable.heart_on else Design.drawable.heart,
                    stringResource(Res.string.like),
                    one,
                    liked,
                ) {
                    actions.like(item, !liked)
                }
                Step(1, Design.drawable.pane_open, stringResource(Res.string.player_unfold), one) {
                    onFold()
                }
            }
        }
    }
}

/** Its lower part leaves for what is behind it. */
private fun Modifier.melting() = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}
    .drawWithCache {
        val rest = Brush.verticalGradient(0.7f to Color.Black, 1f to Color.Transparent)
        onDrawWithContent {
            drawContent()
            drawRect(rest, blendMode = BlendMode.DstIn)
        }
    }

/** From the bottom up, as large as it fits. */
@Composable
private fun Along(item: Item, modifier: Modifier) {
    // A word alone gets smaller, it is not cut in two.
    val words = item.title.trim().any { it.isWhitespace() }
    Column(modifier.upwards().padding(horizontal = 4.dp), Arrangement.Center) {
        Text(
            item.title,
            Modifier.weight(1f, fill = false).semantics { heading() },
            Color.White,
            autoSize = TextAutoSize.StepBased(20.sp, 44.sp, 2.sp),
            overflow = TextOverflow.Ellipsis,
            softWrap = words,
            maxLines = if (words) 2 else 1,
            style = MaterialTheme.typography.displaySmall,
        )
        Text(
            item.by.orEmpty(),
            color = Color.White,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** A quarter of a turn: what is measured as a width is its height on the screen. */
private fun Modifier.upwards() = layout { measurable, constraints ->
    val placed = measurable.measure(Constraints.fixed(constraints.maxHeight, constraints.maxWidth))
    layout(placed.height, placed.width) {
        placed.placeWithLayer(0, placed.width) {
            transformOrigin = TransformOrigin(0f, 0f)
            rotationZ = -90f
        }
    }
}

/** As high as it is wide, unless what is under it would have less than this [rest]. */
private fun Modifier.squareOver(rest: Dp) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = (constraints.maxHeight - rest.roundToPx()).coerceIn(width / 3, width)
    val placed = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placed.place(0, 0) }
}
