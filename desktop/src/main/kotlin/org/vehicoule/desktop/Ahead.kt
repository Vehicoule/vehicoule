package org.vehicoule.desktop

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import androidx.compose.ui.platform.PlatformPrefetchScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** From the start of a frame: what is left of the 8.3 ms of a fast screen stays free. */
private const val ROOM = 6_000_000L

/** A request that is still not done after so many frames is finished at once, whatever it takes. */
private const val PATIENCE = 8

/**
 * Builds the next rows of a list between two frames, as Android does. Compose 1.13.0 asks for them
 * here too, but neither it nor Nucleus 3.0.10 answers: each row was built inside the frame that
 * shows it. All of it happens on the thread of the window.
 */
@OptIn(InternalComposeUiApi::class)
internal class Ahead(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::nanoTime,
) : PlatformPrefetchScheduler {
    private val soon = ArrayDeque<PlatformPrefetchRequest>()
    private val later = ArrayDeque<PlatformPrefetchRequest>()
    private var work: Job? = null
    private var first: PlatformPrefetchRequest? = null
    private var frames = 0

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) = add(soon, request)

    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) = add(later, request)

    private fun add(to: ArrayDeque<PlatformPrefetchRequest>, request: PlatformPrefetchRequest) {
        to += request
        if (work?.isActive == true) return
        work = scope.launch {
            while (soon.isNotEmpty() || later.isNotEmpty()) {
                val start = withFrameNanos { it }
                // The frame is not drawn yet: it goes first.
                delay(1)
                build(start + ROOM)
            }
        }
    }

    private fun build(until: Long) {
        // No room at all counts too, or a slow page would ask for frames for ever.
        if (next() === first) frames++ else frames = 0
        first = next()
        val time =
            object : PlatformPrefetchRequestScope {
                override fun availableTimeNanos() =
                    if (frames >= PATIENCE) Long.MAX_VALUE else (until - now()).coerceAtLeast(0)
            }
        while (frames >= PATIENCE || now() < until) {
            val request = next() ?: return
            val from = if (soon.isNotEmpty()) soon else later
            // Taken out before it runs: one that fails must not come back.
            from.removeFirst()
            if (with(request) { time.execute() }) {
                from.addFirst(request)
                return
            }
            frames = 0
            first = null
        }
    }

    private fun next() = soon.firstOrNull() ?: later.firstOrNull()
}
