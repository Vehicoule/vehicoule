package org.vehicoule.app.player

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.pow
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
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlayProgress
import org.vehicoule.design.PlaySize
import org.vehicoule.design.rememberPlayCorner
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.open

/** Of everything but the cover. */
internal val Edge = 16.dp

/** The size of the play button, half of which is under the cover. */
internal val Play = 96.dp

/**
 * The large player, over everything. It is always composed, at its final place, and each of its
 * parts is only moved and faded: opening it starts nothing new.
 */
@Composable
internal fun LargePlayer(
    growth: Growth,
    near: Near,
    state: PlayerState,
    player: Player,
) =
    BoxWithConstraints(Modifier.fillMaxSize().placed { growth.seen }) {
        val item = near.current.item
        val swipe = rememberSwipe(player, near)
        val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
        // Not the keyboard: it opens on other pages.
        val inside = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        val top = inside.calculateTopPadding() + 64.dp
        // In the middle, and clear of what is cut out of the screen on a side.
        val side =
            max(
                inside.calculateLeftPadding(LayoutDirection.Ltr),
                inside.calculateRightPadding(LayoutDirection.Ltr),
            )
        val width = (maxWidth - side * 2).coerceAtMost(560.dp)
        // Nearly a square, unless what is under it would not fit.
        val image =
            min(width * 0.94f, (maxHeight - top - inside.calculateBottomPadding()) * 0.5f)
                .coerceAtLeast(Play)
        // Two large lines would go up to the buttons.
        val small = image < 170.dp * LocalDensity.current.fontScale
        val corner = rememberPlayCorner(state.playing, PlaySize.LARGE)
        val places = places(maxWidth, maxHeight, width, top, image)
        SideEffect { growth.top = places.sheet.top }
        Box(
            Modifier.fillMaxSize()
                .leads(growth, small = false)
                // Nothing under it is touched. Above it, a touch closes it.
                .pointerInput(growth, places) {
                    detectTapGestures { if (it.y < places.sheet.top) growth.go(false) }
                }
                .drawPlayer(growth, near, swipe, places, corner),
        ) {
            Leaving(growth, item, state, places)
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = top).width(width).fillMaxSize(),
            ) {
                Above(
                    item,
                    { growth.go(false) },
                    Modifier.graphicsLayer {
                        translationY = places.cover(growth).top - places.cover.top
                        alpha = late(growth.part)
                    },
                )
                Box(
                    Modifier.fillMaxWidth()
                        .height(image)
                        .changes(swipe, growth, places.cover.width)
                        .graphicsLayer {
                            translationY = places.cover(growth).bottom - places.cover.bottom
                            // Those of the next one come once its cover is there.
                            alpha =
                                late(growth.part) * (1f - abs(swipe.by) * 2.5f).coerceAtLeast(0f)
                            // The words grow with the cover they are on.
                            val scale = lerp(0.5f, 1f, growth.part)
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(if (ltr) 0f else 1f, 1f)
                        },
                    Alignment.BottomStart,
                ) {
                    Words(
                        item,
                        with(MaterialTheme.typography) {
                            if (small) headlineMedium else displaySmall
                        },
                        if (small) 1 else 2,
                    )
                }
                Controls(
                    growth::seen,
                    state,
                    player,
                    Modifier.offset(y = image + 4.dp).graphicsLayer {
                        translationY = places.cover(growth).bottom - places.cover.bottom
                        alpha = late(growth.part)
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
                            val now = lerp(growth.play.center, places.play, growth.part)
                            translationX = now.x - places.play.x
                            translationY = now.y - places.play.y
                            val scale = lerp(growth.play.width / Play.toPx(), 1f, growth.part)
                            scaleX = scale
                            scaleY = scale
                        },
                )
            }
        }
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
                val now = lerp(growth.play.center, places.play, growth.part)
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

/** What only belongs to the large player comes in the last part of the way. */
private fun late(part: Float) = ((part - 0.45f) / 0.55f).coerceIn(0f, 1f)

/** Measured all the time, so that it is ready, but there only when it is [seen]. */
private fun Modifier.placed(seen: () -> Boolean) = layout { measurable, constraints ->
    val it = measurable.measure(constraints)
    layout(it.width, it.height) { if (seen()) it.place(0, 0) }
}

/** Where the parts of the large player are, in the whole window. [play] is the middle of it. */
internal data class Places(val sheet: Rect, val cover: Rect, val play: Offset) {
    /** Its top follows the finger. It is large a little before, so that what is on it fits. */
    fun cover(growth: Growth): Rect {
        val grown = lerp(growth.cover, cover, early(growth.part, 2))
        return grown.translate(0f, lerp(growth.cover.top, cover.top, growth.part) - grown.top)
    }

    /** As wide as the screen almost at once: nothing that moves with it sticks out. */
    fun sheet(growth: Growth): Rect {
        val grown = lerp(growth.bar, sheet, early(growth.part, 4))
        return Rect(
            grown.left,
            lerp(growth.bar.top, sheet.top, growth.part),
            grown.right,
            grown.bottom,
        )
    }

    private fun early(part: Float, by: Int) = 1f - (1f - part).pow(by)
}

@Composable
private fun places(window: Dp, height: Dp, width: Dp, top: Dp, image: Dp): Places {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return remember(window, height, width, top, image, density, direction) {
        with(density) {
            val start = ((window - width) / 2).toPx()
            val end = start + width.toPx()
            val away = (Edge + Play / 2).toPx()
            val bottom = (top + image).toPx()
            Places(
                Rect(start, top.toPx(), end, height.toPx()),
                Rect(start, top.toPx(), end, bottom),
                Offset(
                    if (direction == LayoutDirection.Ltr) end - away else start + away,
                    bottom,
                ),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Above(item: Item, onClose: () -> Unit, modifier: Modifier) =
    Box(modifier.fillMaxWidth()) {
        BottomSheetDefaults.DragHandle(
            Modifier.align(Alignment.TopCenter).offset(y = (-14).dp),
            color = Color.White,
        )
        OnCover(item, Design.drawable.open, Res.string.player_close, onClose)
    }
