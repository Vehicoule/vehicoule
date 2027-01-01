package org.vehicoule.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

private const val REST_MS = 500L

/**
 * More memory in use than after the last time: less than half of what the app may create before the
 * collector comes by itself. Near enough: what is still needed counts too.
 */
private const val ENOUGH = 6_000_000L

/**
 * Collects the garbage while the hand rests. The collector of a native image stops everything for
 * about 15 ms: left alone, it does so in the middle of a scroll, after some seconds of it.
 */
@Composable
internal fun Modifier.tidiedAtRest(): Modifier {
    val hand = remember { Hand() }
    LaunchedEffect(hand) { hand.tidy() }
    return pointerInput(hand) {
        awaitPointerEventScope {
            while (true) {
                // Seen on its way, and left to those it is for.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                hand.moved(event.changes.any { it.pressed })
            }
        }
    }
}

internal class Hand(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val used: () -> Long = { Runtime.getRuntime().run { totalMemory() - freeMemory() } },
    private val collect: () -> Unit = System::gc,
) {
    private val moves = Channel<Unit>(Channel.CONFLATED)
    private var last = 0L
    private var holds = false

    /** A hand that [holds] something does not rest: near an edge, the list goes on by itself. */
    fun moved(holds: Boolean) {
        last = now()
        this.holds = holds
        moves.trySend(Unit)
    }

    suspend fun tidy() {
        var kept = used()
        while (true) {
            moves.receive()
            while (true) {
                val left = last + REST_MS - now()
                if (holds) moves.receive() else if (left > 0) delay(left) else break
            }
            // Less than before: the collector came by itself.
            kept = minOf(kept, used())
            if (used() - kept < ENOUGH) continue
            collect()
            kept = used()
        }
    }
}
