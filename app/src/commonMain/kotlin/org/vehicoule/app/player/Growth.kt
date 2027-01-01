package org.vehicoule.app.player

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/**
 * How far the player is from small, 0, to large, 1. The finger leads it, and the way itself is only
 * read when measuring and drawing: moving it composes nothing. One finger at a time, and one thing
 * at a time: what it does is decided when it starts to move, and a new movement ends the one
 * before.
 */
@Stable
internal class Growth(private val scope: CoroutineScope, private val onAway: () -> Unit) {

    var part by mutableFloatStateOf(0f)
        private set

    /** How far the small player is pushed down, before it goes away. */
    var away by mutableFloatStateOf(0f)
        private set

    /** It is large, or about to be. */
    var large by mutableStateOf(false)
        private set

    private var opening by mutableStateOf(false)

    /** Some of the large player is on the screen, or the finger may still bring it there. */
    val seen by derivedStateOf { part > 0f || opening }

    /** Where the large one starts, from the top of the window. */
    var top = 0f

    // Where the parts of the small one are. Only read when placing and drawing.
    var bar by mutableStateOf(Rect.Zero)
    var cover by mutableStateOf(Rect.Zero)
    var play by mutableStateOf(Rect.Zero)
    var words by mutableStateOf(Rect.Zero)

    private val distance
        get() = (bar.top - top).coerceAtLeast(MIN_DISTANCE)

    private var movement: Job? = null
    private var finger: Any? = null
    private var leaving = false
    private var backFrom = -1f

    /** A [finger] is there, and whether it may lead. A second one changes nothing. */
    fun hold(finger: Any): Boolean {
        if (this.finger != null) return false
        this.finger = finger
        movement?.cancel()
        backFrom = -1f
        // Caught on its way down, it goes on with that.
        leaving = away > 0f
        opening = part > 0f
        return true
    }

    /** Only the small one can be pushed away: [small] when the finger is on it. */
    fun drag(finger: Any, by: Float, small: Boolean) {
        if (this.finger !== finger) return
        if (!opening && !leaving) if (by < 0 || !small) opening = true else leaving = true
        if (opening) part = (part - by / distance).coerceIn(0f, 1f)
        else away = (away + by).coerceAtLeast(0f)
    }

    /** The finger left at this [speed], in pixels per second. */
    fun letGo(finger: Any, speed: Float, density: Density) {
        if (this.finger !== finger) return
        this.finger = null
        val quick = with(density) { 600.dp.toPx() }
        if (leaving) {
            val leaves = speed > quick || away > with(density) { 32.dp.toPx() } && speed > -quick
            if (leaves) {
                leave()
            } else move { animate(away, 0f) { value, _ -> away = value.coerceAtLeast(0f) } }
        } else go(if (speed > quick) false else speed < -quick || part > 0.5f, -speed / distance)
        leaving = false
        opening = false
    }

    /** The [finger] is no longer followed: nothing it was about to do is done. */
    fun cancel(finger: Any) {
        if (this.finger !== finger) return
        this.finger = null
        leaving = false
        opening = false
        if (part > 0f) go(part > 0.5f)
        else move { animate(away, 0f) { value, _ -> away = value.coerceAtLeast(0f) } }
    }

    /** The small one goes away, and playback with it. */
    fun leave() {
        away = 0f
        onAway()
    }

    /** Nothing while a finger leads it. */
    fun go(large: Boolean, speed: Float = 0f) {
        if (finger != null) return
        this.large = large
        backFrom = -1f
        away = 0f
        move {
            animate(part, if (large) 1f else 0f, speed, Spring) { value, _ ->
                part = value.coerceIn(0f, 1f)
            }
        }
    }

    /** At once, whatever was going on. */
    fun close() {
        movement?.cancel()
        finger = null
        backFrom = -1f
        large = false
        opening = false
        leaving = false
        part = 0f
        away = 0f
    }

    /** The system's back gesture: a little of the way, from where it is. Null once it is over. */
    fun peek(back: Float?) {
        if (!large || finger != null) return
        if (back == null) {
            if (backFrom >= 0f) go(true)
            return
        }
        if (backFrom < 0f) {
            movement?.cancel()
            backFrom = part
        }
        part = backFrom * (1f - back * 0.15f)
    }

    private fun move(how: suspend () -> Unit) {
        movement?.cancel()
        movement = scope.launch { how() }
    }
}

/** Before the small one is placed, or if the two are at the same height. */
private const val MIN_DISTANCE = 200f

private val Spring: AnimationSpec<Float> = spring(0.975f, 360f, 0.0005f)

@Composable
internal fun rememberGrowth(onAway: () -> Unit): Growth {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onAway)
    return remember { Growth(scope) { latest() } }
}

/** Up and down, on the small player as on the large one. */
@Composable
internal fun Modifier.leads(growth: Growth, small: Boolean): Modifier {
    val density = LocalDensity.current
    val finger = remember { Any() }
    val cut = rememberCut { growth.cancel(finger) }
    return draggable(
        rememberDraggableState { growth.drag(finger, it, small) },
        Orientation.Vertical,
        interactionSource = cut,
        onDragStarted = {
            // Under a large one that has just left, the finger has nothing to lead.
            if (small || growth.seen) {
                val _ = growth.hold(finger)
            }
        },
        onDragStopped = { growth.letGo(finger, it, density) },
    )
}

/**
 * Runs [then] when the system takes the gesture back, or when what was under the finger goes away:
 * `draggable` tells it here first, then as if the finger had left.
 */
@Composable
internal fun rememberCut(then: () -> Unit): MutableInteractionSource {
    val latest by rememberUpdatedState(then)
    val cut = remember { Cut { latest() } }
    DisposableEffect(cut) { onDispose { latest() } }
    return cut
}

private class Cut(private val then: () -> Unit) : MutableInteractionSource {
    override val interactions = emptyFlow<Interaction>()

    override suspend fun emit(interaction: Interaction) {
        val _ = tryEmit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        if (interaction is DragInteraction.Cancel) then()
        return true
    }
}
