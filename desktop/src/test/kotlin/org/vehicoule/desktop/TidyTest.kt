package org.vehicoule.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class TidyTest {
    private var used = 20_000_000L
    private val collected = mutableListOf<Long>()

    private fun TestScope.hand(): Hand {
        val hand =
            Hand({ currentTime }, { used }) {
                collected += currentTime
                used = 20_000_000
            }
        backgroundScope.launch { hand.tidy() }
        runCurrent()
        return hand
    }

    @Test
    fun `nothing is collected while the hand moves, once when it rests`() = runTest {
        val hand = hand()
        used += 10_000_000
        repeat(20) {
            hand.moved(false)
            advanceTimeBy(100)
        }
        assertEquals(emptyList(), collected)
        advanceTimeBy(5_000)
        assertEquals(listOf(2_400L), collected)
    }

    @Test
    fun `a move at the very end of the rest is still seen`() = runTest {
        val hand = hand()
        used += 10_000_000
        hand.moved(false)
        // Ahead of the wait that ends at the same moment.
        advanceTimeBy(500)
        hand.moved(false)
        advanceTimeBy(499)
        assertEquals(emptyList(), collected)
        advanceTimeBy(2)
        assertEquals(listOf(1_000L), collected)
    }

    @Test
    fun `a hand that holds something does not rest`() = runTest {
        val hand = hand()
        used += 10_000_000
        hand.moved(true)
        advanceTimeBy(10_000)
        assertEquals(emptyList(), collected)
        hand.moved(false)
        advanceTimeBy(501)
        assertEquals(1, collected.size)
    }

    @Test
    fun `little garbage is left alone`() = runTest {
        val hand = hand()
        used += 1_000_000
        hand.moved(false)
        advanceTimeBy(5_000)
        assertEquals(emptyList(), collected)
    }

    @Test
    fun `after the collector came by itself, it counts from there`() = runTest {
        val hand = hand()
        used = 12_000_000
        hand.moved(false)
        advanceTimeBy(1_000)
        used = 19_000_000
        hand.moved(false)
        advanceTimeBy(1_000)
        assertEquals(1, collected.size)
    }
}
