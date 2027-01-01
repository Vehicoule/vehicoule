package org.vehicoule.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class TidyTest {
    private var used = 20_000_000L
    private var collected = 0

    private fun run(moves: suspend (Channel<Unit>) -> Unit) = runBlocking {
        val moved = Channel<Unit>(Channel.CONFLATED)
        val tidy = launch {
            tidy(moved, 200.milliseconds, { used }) {
                collected++
                used = 20_000_000
            }
        }
        delay(20)
        moves(moved)
        tidy.cancel()
    }

    @Test
    fun `nothing is collected while the hand moves, once when it rests`() = run { moved ->
        used += 10_000_000
        repeat(20) {
            moved.send(Unit)
            delay(20)
        }
        assertEquals(0, collected)
        delay(600)
        assertEquals(1, collected)
    }

    @Test
    fun `little garbage is left alone`() = run { moved ->
        used += 1_000_000
        moved.send(Unit)
        delay(500)
        assertEquals(0, collected)
    }

    @Test
    fun `what the collector took by itself is not counted`() = run { moved ->
        used = 12_000_000
        moved.send(Unit)
        delay(400)
        used = 19_000_000
        moved.send(Unit)
        delay(500)
        assertEquals(1, collected)
    }
}
