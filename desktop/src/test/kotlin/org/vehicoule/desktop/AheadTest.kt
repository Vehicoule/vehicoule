package org.vehicoule.desktop

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class, InternalComposeUiApi::class)
class AheadTest {
    private val frames = BroadcastFrameClock()
    private val done = mutableListOf<String>()
    private var time = 0L

    private fun TestScope.ahead() = Ahead(backgroundScope + frames) { time }

    private fun request(
        name: String,
        work: PlatformPrefetchRequestScope.() -> Boolean = { false },
    ) =
        object : PlatformPrefetchRequest {
            override fun PlatformPrefetchRequestScope.execute(): Boolean {
                done += name
                return work()
            }
        }

    /** One frame, whose drawing takes [drawing]. False when nobody asked for it. */
    private fun TestScope.frame(drawing: Long = 1_000_000, late: Long = 0): Boolean {
        runCurrent()
        if (!frames.hasAwaiters) return false
        val start = time
        time += late
        val before = done.size
        frames.sendFrame(start)
        runCurrent()
        time += drawing
        assertEquals(before, done.size, "the frame is drawn first")
        advanceTimeBy(2)
        return true
    }

    private fun TestScope.framesAsked(drawing: Long = 1_000_000): Int {
        var asked = 0
        while (asked < 100 && frame(drawing)) asked++
        return asked
    }

    @Test
    fun `what is needed soon goes first, after the frame`() = runTest {
        val ahead = ahead()
        ahead.scheduleLowPriorityPrefetch(request("later"))
        ahead.scheduleHighPriorityPrefetch(request("soon 1"))
        ahead.scheduleHighPriorityPrefetch(request("soon 2"))
        runCurrent()
        assertEquals(emptyList(), done)
        assertEquals(1, framesAsked())
        assertEquals(listOf("soon 1", "soon 2", "later"), done)
    }

    @Test
    fun `a frame has room for some of them, the next one for the rest`() = runTest {
        val ahead = ahead()
        for (i in 1..3) ahead.scheduleHighPriorityPrefetch(
            request("$i") {
                time += 3_000_000
                false
            },
        )
        assertEquals(2, framesAsked())
        assertEquals(listOf("1", "2", "3"), done)
    }

    @Test
    fun `the room starts with the frame, not when it is heard of`() = runTest {
        var given = 0L
        ahead()
            .scheduleHighPriorityPrefetch(
                request("row") {
                    given = availableTimeNanos()
                    false
                },
            )
        frame(drawing = 1_000_000, late = 2_000_000)
        assertEquals(3_000_000, given)
    }

    @Test
    fun `frames without any room do not go on for ever`() = runTest {
        ahead().scheduleHighPriorityPrefetch(request("row"))
        assertTrue(framesAsked(drawing = 20_000_000) in 2..15)
        assertEquals(listOf("row"), done)
    }

    @Test
    fun `a request that never has enough room is done all the same, and it alone`() = runTest {
        val given = mutableListOf<Long>()
        val ahead = ahead()
        ahead.scheduleLowPriorityPrefetch(
            request("large") {
                given += availableTimeNanos()
                given.last() < Long.MAX_VALUE
            },
        )
        repeat(8) { frame() }
        var other = 0L
        ahead.scheduleHighPriorityPrefetch(
            request("soon") {
                other = availableTimeNanos()
                false
            },
        )
        assertTrue(framesAsked() < 15)
        assertTrue(other in 1..6_000_000, "$other")
        assertEquals(Long.MAX_VALUE, given.last())
    }

    @Test
    fun `a request often passed by others is done too`() = runTest {
        val ahead = ahead()
        var given = 0L
        ahead.scheduleLowPriorityPrefetch(
            request("large") {
                given = availableTimeNanos()
                given < Long.MAX_VALUE
            },
        )
        repeat(20) {
            ahead.scheduleHighPriorityPrefetch(request("soon"))
            frame()
        }
        assertEquals(Long.MAX_VALUE, given)
        assertFalse(frames.hasAwaiters)
    }

    @Test
    fun `a request that fails does not come back`() = runTest {
        val ahead = ahead()
        ahead.scheduleHighPriorityPrefetch(request("bad") { throw CancellationException() })
        frame()
        ahead.scheduleHighPriorityPrefetch(request("good"))
        framesAsked()
        assertEquals(listOf("bad", "good"), done)
        assertFalse(frames.hasAwaiters)
    }
}
