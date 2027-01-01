package org.vehicoule.app.player

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    var near by mutableStateOf(start)
    private var way by mutableFloatStateOf(0f)
    private var side = 0
    private var to by mutableStateOf<EntryId?>(null)
    private var movement: Job? = null

    /** How far what plays now is from its place. Only read when drawing. */
    val by
        get() = if (near.current.id == to) way - side else way

    private fun next(side: Int) = if (side > 0) near.after else near.before

    fun hold() {
        movement?.cancel()
        way = by
        to = null
    }

    fun drag(by: Float) {
        val after = way + by
        // Nothing on that side: it resists.
        val free = next(if (after > 0) 1 else -1) != null
        way = if (free) after.coerceIn(-1f, 1f) else way + by * 0.2f
    }

    /** At this [speed], in covers per second. */
    fun letGo(speed: Float) {
        val now = way
        val wanted =
            if (now > 0 && (speed > 1 || speed > -1 && now > 0.4f)) 1
            else if (now < 0 && (speed < -1 || speed < 1 && now < -0.4f)) -1 else 0
        val entry = if (wanted == 0) null else next(wanted)
        movement?.cancel()
        movement = scope.launch {
            if (entry == null) return@launch animate(way, 0f, speed, Movement) { v, _ -> way = v }
            side = wanted
            to = entry.id
            player.jump(entry.id)
            animate(way, wanted.toFloat(), speed, Movement) { v, _ -> way = v }
            val there =
                withTimeoutOrNull(2_000) {
                    snapshotFlow { near.current.id }.first { it == entry.id }
                }
            to = null
            // The player did not go there: its cover comes back.
            if (there == null) animate(way, 0f, 0f, Movement) { v, _ -> way = v } else way = 0f
        }
    }
}

private val Movement = spring(1f, 500f, 0.001f)

@Composable
internal fun rememberSwipe(player: Player, near: Near): Swipe {
    val scope = rememberCoroutineScope()
    val swipe = remember(player) { Swipe(scope, player, near) }
    swipe.near = near
    return swipe
}

/** From side to side, over a cover that is [width] pixels wide. */
@Composable
internal fun Modifier.changes(swipe: Swipe, width: Float): Modifier {
    val forward =
        if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f / width else 1f / width
    return draggable(
        rememberDraggableState { swipe.drag(it * forward) },
        Orientation.Horizontal,
        onDragStarted = { swipe.hold() },
        onDragStopped = { swipe.letGo(it * forward) },
    )
}
