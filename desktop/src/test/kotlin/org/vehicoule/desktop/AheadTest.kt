package org.vehicoule.desktop

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@OptIn(InternalComposeUiApi::class)
class AheadTest {
    private val done = mutableListOf<String>()
    private var time = 0L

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

    /** Gives frames to [Ahead] until it asks for no more of them: how many it took. */
    private fun run(use: (Ahead) -> Unit): Int = runBlocking {
        val frames = BroadcastFrameClock()
        val work = Job(coroutineContext.job)
        use(Ahead(this + frames + work) { time })
        assertEquals(emptyList(), done, "nothing is done inside the frame that asks for it")
        var shown = 0
        withTimeout(5_000) {
            while (work.children.any()) {
                if (frames.hasAwaiters) {
                    frames.sendFrame(0)
                    shown++
                }
                delay(1)
            }
        }
        work.cancel()
        shown
    }

    @Test
    fun `what is needed soon goes first`() {
        run {
            it.scheduleLowPriorityPrefetch(request("later"))
            it.scheduleHighPriorityPrefetch(request("soon 1"))
            it.scheduleHighPriorityPrefetch(request("soon 2"))
        }
        assertEquals(listOf("soon 1", "soon 2", "later"), done)
    }

    @Test
    fun `a frame has room for some of them, the next one for the rest`() {
        val frames = run { ahead ->
            for (i in 1..3) ahead.scheduleHighPriorityPrefetch(
                request("$i") {
                    time += 4_000_000
                    false
                },
            )
        }
        assertEquals(listOf("1", "2", "3"), done)
        assertEquals(2, frames)
    }

    @Test
    fun `a request that asks for more room than there is ends up done`() {
        var given = 0L
        val frames = run { ahead ->
            ahead.scheduleHighPriorityPrefetch(
                request("large") {
                    given = availableTimeNanos()
                    given < 1_000_000_000
                },
            )
            ahead.scheduleLowPriorityPrefetch(request("after"))
        }
        assertEquals(Long.MAX_VALUE, given)
        assertEquals("after", done.last())
        assertTrue(frames in 5..15, "$frames frames")
    }
}
