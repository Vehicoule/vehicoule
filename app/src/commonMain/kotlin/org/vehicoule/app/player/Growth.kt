package org.vehicoule.app.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * How far the player is from small, 0, to large, 1. The finger leads it, and it is only read when
 * measuring and drawing: moving it composes nothing.
 */
@Stable
internal class Growth(
    private val scope: CoroutineScope,
    /** What is drawn of the small one while it leaves: its words, and the ring around play. */
    val words: GraphicsLayer,
    val ring: GraphicsLayer,
    private val onAway: () -> Unit,
) {
    private val way = Animatable(0f).apply { updateBounds(0f, 1f) }
    private val down = Animatable(0f).apply { updateBounds(0f) }
    val part
        get() = way.value

    /** How far the small player is pushed down, before it goes away. */
    val away
        get() = down.value

    /** Some of the large player is on the screen. */
    val seen by derivedStateOf { way.value > 0f }

    /** It is large, or about to be. */
    var large by mutableStateOf(false)
        private set

    /** Where the large one starts, from the top of the window. */
    var top = 0f

    private val distance
        get() = (bar.top - top).coerceAtLeast(1f)

    // Where the parts of the small one are. Only read when drawing.
    var bar by mutableStateOf(Rect.Zero)
    var cover by mutableStateOf(Rect.Zero)
    var play by mutableStateOf(Rect.Zero)
    var wordsAt by mutableStateOf(Offset.Zero)

    fun drag(by: Float) {
        scope.launch {
            if (way.value == 0f && (by > 0 || down.value > 0f)) down.snapTo(down.value + by)
            else way.snapTo(way.value - by / distance)
        }
    }

    /** The finger left at this [speed], in pixels per second. */
    fun letGo(speed: Float, density: Density) {
        val quick = with(density) { 600.dp.toPx() }
        if (down.value > 0f) {
            val leaves = speed > quick || down.value > with(density) { 32.dp.toPx() }
            if (leaves) onAway()
            scope.launch { if (leaves) down.snapTo(0f) else down.animateTo(0f) }
        } else {
            val opens = if (speed > quick) false else if (speed < -quick) true else part > 0.5f
            go(opens, -speed / distance)
        }
    }

    fun go(large: Boolean, speed: Float = 0f) {
        this.large = large
        scope.launch {
            way.animateTo(if (large) 1f else 0f, spring(0.975f, 360f, 0.0005f), speed)
        }
    }

    /** At once. */
    suspend fun close() {
        large = false
        way.snapTo(0f)
    }

    /** The system's back gesture: a little of the way, until it is let go. */
    fun peek(back: Float) {
        scope.launch { way.snapTo(1f - back * 0.15f) }
    }
}

@Composable
internal fun rememberGrowth(onAway: () -> Unit): Growth {
    val scope = rememberCoroutineScope()
    val words = rememberGraphicsLayer()
    val ring = rememberGraphicsLayer()
    return remember { Growth(scope, words, ring, onAway) }
}

/** Up and down, on the small player as on the large one. */
@Composable
internal fun Modifier.leads(growth: Growth): Modifier {
    val density = LocalDensity.current
    return draggable(
        rememberDraggableState(growth::drag),
        Orientation.Vertical,
        onDragStopped = { growth.letGo(it, density) },
    )
}

/** Drawn as usual, and kept in [layer] to be drawn elsewhere. */
internal fun Modifier.keptIn(layer: GraphicsLayer) = drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    layer.alpha = 1f
    drawLayer(layer)
}
