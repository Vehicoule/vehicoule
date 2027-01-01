package org.vehicoule.app.player

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** How far the [list] of the large player has scrolled: what is above it follows. */
@Stable
internal class Fold(val list: LazyListState) {
    /**
     * In pixels. Its first item is as high as all that is above: after it, everything is folded.
     */
    val by: Float
        get() =
            if (list.firstVisibleItemIndex > 0) Float.MAX_VALUE
            else list.firstVisibleItemScrollOffset.toFloat()
}

/**
 * The sheet rests where it starts or at the top of the screen, [top] pixels higher. Between them
 * only at the end of a queue too short to bring it there: its last row would be out of reach.
 */
@Composable
internal fun Settles(fold: Fold, top: Float) =
    LaunchedEffect(fold, top) {
        // Also when nothing scrolls: a queue that gets shorter moves it, a longer one gives it
        // room.
        snapshotFlow {
            val list = fold.list
            if (list.isScrollInProgress || !list.canScrollForward) 0f else fold.by
        }
            .collect { by ->
                if (by < 1f || by > top - 1f) return@collect
                val way = if (by < top / 2) -by else top - by
                try {
                    fold.list.animateScrollBy(way)
                } catch (_: CancellationException) {
                    // A finger took it: it settles again after that.
                    currentCoroutineContext().ensureActive()
                }
            }
    }

/** At its start, the list hands the finger over to [growth], which closes the sheet. */
@Composable
internal fun Modifier.closes(growth: Growth): Modifier {
    val density = LocalDensity.current
    val closing = remember(growth, density) { Closing(growth, density) }
    DisposableEffect(closing) { onDispose { growth.cancel(closing) } }
    return nestedScroll(closing).pointerInput(closing) {
        coroutineScope {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val touched = event.changes.any { it.pressed }
                    val left = closing.touched && !touched
                    closing.touched = touched && event.type != PointerEventType.Scroll
                    if (left) launch { closing.release() }
                }
            }
        }
    }
}

private class Closing(private val growth: Growth, private val density: Density) :
    NestedScrollConnection {
    /** The wheel of a mouse scrolls too, but it never lets go. */
    var touched = false
    private var holds = false

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (!touched || source != NestedScrollSource.UserInput) return Offset.Zero
        // Caught on its way, the sheet moves before its list.
        if (!holds && growth.part < 1f) holds = growth.hold(this)
        if (!holds) return if (growth.part < 1f) available else Offset.Zero
        if (growth.part == 1f && available.y < 0) {
            holds = false
            growth.cancel(this)
            return Offset.Zero
        }
        growth.drag(this, available.y, small = false)
        return available
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (!touched || source != NestedScrollSource.UserInput || available.y <= 0)
            return Offset.Zero
        if (!holds) holds = growth.hold(this)
        if (holds) growth.drag(this, available.y, small = false)
        return available
    }

    /** No finger is left. The list says so itself, unless it was led by something else. */
    suspend fun release() {
        repeat(2) { withFrameNanos {} }
        if (!holds || touched) return
        holds = false
        growth.cancel(this)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!holds) return Velocity.Zero
        // Another finger still leads it.
        if (touched) return available
        holds = false
        growth.letGo(this, available.y, density)
        return available
    }
}
