package org.vehicoule.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull

/** Less than half of what the app may create before the collector comes by itself. */
private const val ENOUGH = 6_000_000L

/**
 * Collects the garbage while the hand rests. The collector of a native image stops everything for
 * about 15 ms: left alone, it does so in the middle of a scroll, after some seconds of it.
 */
@Composable
internal fun Modifier.tidiedAtRest(): Modifier {
    val moved = remember { Channel<Unit>(Channel.CONFLATED) }
    LaunchedEffect(moved) { tidy(moved) }
    return pointerInput(moved) {
        awaitPointerEventScope {
            while (true) {
                // Seen on its way, and left to those it is for.
                awaitPointerEvent(PointerEventPass.Initial)
                moved.trySend(Unit)
            }
        }
    }
}

internal suspend fun tidy(
    moved: ReceiveChannel<Unit>,
    rest: Duration = 500.milliseconds,
    used: () -> Long = { Runtime.getRuntime().run { totalMemory() - freeMemory() } },
    collect: () -> Unit = System::gc,
) {
    var kept = used()
    while (true) {
        moved.receive()
        do {
            val again = withTimeoutOrNull(rest) { moved.receive() }
        } while (again != null)
        // The collector came by itself in between.
        kept = minOf(kept, used())
        if (used() - kept < ENOUGH) continue
        collect()
        kept = used()
    }
}
