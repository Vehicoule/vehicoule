package org.vehicoule.app.lists

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.move
import org.vehicoule.app.res.move_down
import org.vehicoule.app.res.move_up
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.handle

/**
 * Rows that are moved by their handle. [items] is the order on the screen: it changes under the
 * finger, and [onMoved] is only told once the row is let go. Nothing official does this.
 */
@Stable
internal class Moving<T : Any>(
    private val list: LazyListState,
    /** How many lines of the list come before the rows. */
    private val above: Int,
    private val scope: CoroutineScope,
    private val touch: HapticFeedback,
    /** As given to the list. */
    val key: (T) -> String,
    /** What lies over the top of the list, in pixels. */
    private val hidden: () -> Float,
    private val onMoved: (item: T, before: T?) -> Unit,
) {
    val items = mutableStateListOf<T>()

    /** Under the finger, then until it is back in line with the others. */
    var held by mutableStateOf<String?>(null)
        private set

    /** One finger at a time. */
    private var dragging = false

    /** Where the finger wants the top of the held row, from the top of the list. */
    private var top by mutableFloatStateOf(0f)

    /** Its place in [items], and where it was. */
    private var at = 0
    private var from = 0
    private var job: Job? = null

    /** How far the held row is from its place. Read when drawing. */
    val offset: Float
        get() = row()?.let { top - it.offset } ?: 0f

    private fun row(): LazyListItemInfo? = held?.let { held ->
        list.layoutInfo.visibleItemsInfo.find { it.key == held }
    }

    /** False when it cannot be held now: another finger holds one. */
    fun hold(item: T): Boolean {
        val here = items.indexOf(item)
        if (dragging || here < 0) return false
        job?.cancel()
        // Taken again before it was in line: it stays under the finger.
        val again = held == key(item)
        held = key(item)
        val row = row()
        if (row == null) {
            held = null
            return false
        }
        dragging = true
        at = here
        from = here
        if (!again) top = row.offset.toFloat()
        touch.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        job = scope.launch { followEdges(top) }
        return true
    }

    fun drag(by: Float) {
        top += by
        swap()
    }

    /** Also when the row or the whole page goes away under the finger. */
    fun letGo() {
        dragging = false
        job?.cancel()
        val item = items.getOrNull(at)
        if (item != null && at != from) onMoved(item, items.getOrNull(at + 1))
        job = scope.launch {
            // Its last change of place may not be measured yet.
            if (!measured()) withFrameNanos {}
            // The row does not jump into its place.
            AnimationState(offset).animateTo(0f, spring(stiffness = 600f)) {
                row()?.let { top = it.offset + value }
            }
            held = null
        }
    }

    /** The same without a finger, for a screen reader. */
    fun step(item: T, by: Int): Boolean {
        val here = items.indexOf(item)
        val to = here + by
        if (held != null || here < 0 || to !in items.indices) return false
        move(here, to)
        onMoved(item, items.getOrNull(to + 1))
        return true
    }

    private fun move(here: Int, to: Int) {
        // The list follows its first row by its key: it would leave with it.
        val first = list.firstVisibleItemIndex
        if (first - above in minOf(here, to)..maxOf(here, to))
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        items.add(to, items.removeAt(here))
    }

    /** Between a move and the next measure, places are those of before. */
    private fun measured() = row()?.let { it.index - above == at } != false

    /** A row gives way once the held one covers half of it. */
    private fun swap() {
        val row = row() ?: return
        if (!measured()) return
        val bottom = top + row.size
        var to = at
        for (other in list.layoutInfo.visibleItemsInfo) {
            val place = other.index - above
            val middle = other.offset + other.size / 2f
            if (place !in items.indices) continue
            if (place < to && top < middle) to = place
            if (place > at && bottom > middle) to = place
        }
        if (to == at) return
        move(at, to)
        at = to
        touch.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    /**
     * Held near an edge, a row makes the list go on. One taken there, at [start], first has to be
     * brought towards the edge, or to have left it.
     */
    private suspend fun followEdges(start: Float) {
        var left = false
        var before = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            // A slow frame does not throw the row out of the screen.
            val seconds = ((now - before) / 1e9f).coerceAtMost(0.05f)
            before = now
            // The wheel of a mouse may have moved what is under the row.
            swap()
            val row = row() ?: continue
            val layout = list.layoutInfo
            val edge = row.size.toFloat()
            val over = top + 2 * edge - layout.viewportEndOffset
            val under = layout.viewportStartOffset + hidden() + edge - top
            val speed =
                when {
                    over > 0 && (left || top > start) -> (over / edge).coerceAtMost(1f)
                    under > 0 && (left || top < start) -> -(under / edge).coerceAtMost(1f)
                    else -> 0f
                }
            if (over <= 0 && under <= 0) left = true
            if (speed != 0f) list.scrollBy(speed * seconds * ROWS_PER_SECOND * edge)
        }
    }
}

private const val ROWS_PER_SECOND = 14

@Composable
internal fun <T : Any> rememberMoving(
    list: LazyListState,
    above: Int,
    key: (T) -> String,
    hidden: () -> Float = { 0f },
    /** What is known already: a page one comes back to is not empty, or it would be at its top. */
    first: List<T> = emptyList(),
    onMoved: (item: T, before: T?) -> Unit,
): Moving<T> {
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val latest by rememberUpdatedState(onMoved)
    val over by rememberUpdatedState(hidden)
    return remember(list, above) {
        Moving(list, above, scope, touch, key, { over() }) { item, before -> latest(item, before) }
            .also { it.items += first }
    }
}

/** For a row of [moving]: the held one is over the others, which slide to make room. */
@Composable
internal fun <T : Any> LazyItemScope.moved(moving: Moving<T>, item: T): Modifier =
    if (moving.held == moving.key(item))
        Modifier.zIndex(1f).graphicsLayer { translationY = moving.offset }
    else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)

/** What the finger holds to move a row, at its [place]. A screen reader has two actions instead. */
@Composable
internal fun <T : Any> Handle(moving: Moving<T>, item: T, place: Int, onHold: () -> Unit) {
    val up = stringResource(Res.string.move_up)
    val down = stringResource(Res.string.move_down)
    val last = moving.items.lastIndex
    val latest by rememberUpdatedState(item)
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    val here = remember { BringIntoViewRequester() }
    // Moved by the keyboard, it stays on the screen.
    LaunchedEffect(place) { if (focused) here.bringIntoView() }
    Icon(
        painterResource(Design.drawable.handle),
        stringResource(Res.string.move),
        Modifier.bringIntoViewRequester(here)
            .onKeyEvent {
                // Alone, an arrow goes to the next row.
                val by =
                    when (it.key) {
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        else -> 0
                    }
                val moves = by != 0 && it.isAltPressed
                if (moves && it.type == KeyEventType.KeyDown) moving.step(latest, by)
                moves
            }
            .indication(touch, ripple(bounded = false, radius = 24.dp))
            .focusable(interactionSource = touch)
            .pointerInput(moving) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val mouse = down.type == PointerType.Mouse
                    if (mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                    var over = 0f
                    val drag =
                        awaitVerticalTouchSlopOrCancellation(down.id) { change, by ->
                            change.consume()
                            over = by
                        }
                    if (drag == null || !moving.hold(latest)) return@awaitEachGesture
                    // Not the official detector: it says nothing when the row goes away.
                    try {
                        onHold()
                        moving.drag(over)
                        verticalDrag(drag.id) {
                            moving.drag(it.positionChange().y)
                            it.consume()
                        }
                    } finally {
                        moving.letGo()
                    }
                }
            }
            .semantics {
                customActions =
                    listOfNotNull(
                        CustomAccessibilityAction(up) { moving.step(latest, -1) }
                            .takeIf { place > 0 },
                        CustomAccessibilityAction(down) { moving.step(latest, 1) }
                            .takeIf { place < last },
                    )
            }
            // As large as a finger, around an icon of the usual size.
            .size(48.dp)
            .padding(12.dp),
    )
}
