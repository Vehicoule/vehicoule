package org.vehicoule.app.player

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Player

/** What plays, with what is before and after it: three covers side by side. */
internal data class Near(val current: Entry, val before: Entry?, val after: Entry?)

/**
 * The cover follows the finger to another track. 1 is a whole cover towards [Near.after], -1
 * towards [Near.before]. What plays changes as soon as the finger leaves, whenever the player
 * answers, and the covers go on from where they are.
 */
@Stable
internal class Swipe(private val scope: CoroutineScope, private val player: Player, start: Near) {
    private var near = start

    /** How far what plays is from its place. Only read when drawing. */
    var by by mutableFloatStateOf(0f)
        private set

    private var speed = 0f
    private var held = false
    private var movement: Job? = null

    /** What the player was asked for and does not play yet, and on which side it is. */
    private var to: EntryId? = null
    private var side = 0

    private fun next(side: Int) = if (side > 0) near.after else near.before

    /** What plays changed. If it is what the finger chose, its cover goes on from where it is. */
    fun follow(new: Near) {
        val changed = new.current.id != near.current.id
        near = new
        if (!changed) return
        val chosen = new.current.id == to
        to = null
        movement?.cancel()
        by = if (chosen) by - side else 0f
        if (chosen && !held) move(0f)
    }

    fun hold() {
        movement?.cancel()
        speed = 0f
        held = true
    }

    fun drag(by: Float) {
        val after = this.by + by
        // Nothing on that side: it resists.
        val free = next(if (after > 0) 1 else -1) != null
        this.by = if (free) after.coerceIn(-1f, 1f) else this.by + by * 0.2f
    }

    /** At this [speed], in covers per second. */
    fun letGo(speed: Float) {
        this.speed = speed
        held = false
        val wanted =
            if (by > 0 && (speed > 1 || speed > -1 && by > 0.4f)) 1
            else if (by < 0 && (speed < -1 || speed < 1 && by < -0.4f)) -1 else 0
        val entry = if (wanted == 0) null else next(wanted)
        if (entry == null) return move(0f)
        side = wanted
        to = entry.id
        move(wanted.toFloat()) {
            // The player does not go there: its cover comes back.
            delay(2_000)
            to = null
            animate(by, 0f, 0f, Movement) { value, _ -> by = value }
        }
        player.jump(entry.id)
    }

    /** The finger is no longer followed: what plays comes back. */
    fun cancel() {
        held = false
        move(0f)
    }

    private fun move(to: Float, then: suspend () -> Unit = {}) {
        movement?.cancel()
        movement = scope.launch {
            animate(by, to, speed, Movement) { value, now ->
                by = value
                speed = now
            }
            then()
        }
    }
}

private val Movement = spring(1f, 500f, 0.001f)

@Composable
internal fun rememberSwipe(player: Player, near: Near): Swipe {
    val scope = rememberCoroutineScope()
    val swipe = remember(player) { Swipe(scope, player, near) }
    SideEffect { swipe.follow(near) }
    return swipe
}

/**
 * From side to side, over a cover that is [width] pixels wide. Only once the player is large, and
 * with the same finger as [growth]: it cannot close under it.
 */
@Composable
internal fun Modifier.changes(swipe: Swipe, growth: Growth, width: Float): Modifier {
    val side = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val forward = side / width.coerceAtLeast(1f)
    val finger = remember { Any() }
    var leads by remember { mutableStateOf(false) }
    val cut = rememberCut {
        if (leads) {
            leads = false
            growth.cancel(finger)
            swipe.cancel()
        }
    }
    return draggable(
        rememberDraggableState { if (leads) swipe.drag(it * forward) },
        Orientation.Horizontal,
        interactionSource = cut,
        onDragStarted = {
            leads = growth.part == 1f && growth.hold(finger)
            if (leads) swipe.hold()
        },
        onDragStopped = {
            if (leads) {
                leads = false
                growth.cancel(finger)
                swipe.letGo(it * forward)
            }
        },
    )
}
