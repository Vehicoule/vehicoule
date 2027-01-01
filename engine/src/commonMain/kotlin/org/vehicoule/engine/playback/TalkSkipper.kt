package org.vehicoule.engine.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Talk

/**
 * Jumps over the [Talk] of the current song when the sound reaches it. What the user seeks into is
 * played. [jump] takes the place to go to, which is the duration when nothing follows.
 */
internal class TalkSkipper(
    private val scope: CoroutineScope,
    private val post: (() -> Unit) -> Unit,
    private val durationMs: () -> Long?,
    private val jump: (Long) -> Unit,
) {
    private var given = emptyList<Talk>()

    /** Only what starts after it is jumped over. Before zero: everything is. */
    private var afterMs = FROM_START
    private var job: Job? = null
    private var turn = 0L

    /** None when they leave too little to be right. */
    private val parts: List<Talk>
        get() {
            if (given.isEmpty()) return given
            val end = durationMs() ?: return given
            return if (end - given.sumOf(::lengthMs) < LEAST_MS) emptyList() else given
        }

    private fun lengthMs(part: Talk): Long =
        (minOf(part.toMs, durationMs() ?: part.toMs) - part.fromMs).coerceAtLeast(0)

    /** Where the song itself starts. */
    private val startMs
        get() = parts.firstOrNull()?.takeIf { it.fromMs == 0L }?.toMs ?: 0L

    /** Another song, from its start. */
    fun reset(talk: List<Talk> = emptyList()) {
        stop()
        afterMs = FROM_START
        given = talk.tidy()
    }

    /** The same song is there again, or at last. Answers where to start it, for [fromMs] asked. */
    fun opened(talk: List<Talk>, fromMs: Long): Long {
        given = talk.tidy()
        if (fromMs > 0L) return fromMs.also { afterMs = it }
        return if (afterMs < 0L) restart() else fromMs
    }

    /** Back to the start of the song, and not because the user wants to hear what is there. */
    fun restart(): Long {
        afterMs = if (startMs > 0L) startMs else FROM_START
        return startMs
    }

    /** The user went there. */
    fun soughtTo(positionMs: Long) {
        afterMs = positionMs
    }

    /** It sounds, and is there now. */
    fun follow(positionMs: Long) {
        stop()
        val next = ahead(positionMs).firstOrNull() ?: return
        val mine = turn
        job = scope.launch {
            delay(next.fromMs - positionMs)
            post { if (mine == turn) leave(next) }
        }
    }

    /** It no longer sounds, or not from there. */
    fun stop() {
        turn++
        job?.cancel()
        job = null
    }

    private fun leave(part: Talk) {
        stop()
        afterMs = part.toMs
        val end = durationMs()
        jump(if (end != null && part.toMs > end - EDGE_MS) end else part.toMs)
    }

    private fun ahead(positionMs: Long) = parts.filter {
        it.fromMs > afterMs && it.toMs > positionMs
    }

    /** How much of what remains will not be heard. */
    fun aheadMs(positionMs: Long): Long = ahead(positionMs).sumOf(::lengthMs)

    /** How much of the song itself is before [positionMs]. */
    fun sinceStartMs(positionMs: Long): Long =
        if (positionMs < startMs) positionMs else positionMs - startMs

    private companion object {
        const val FROM_START = -1L
        const val LEAST_MS = 30_000L
    }
}

/** As near as that to an end of the song, it is the end. Shorter than that, it is not worth it. */
private const val EDGE_MS = 1_000L

internal val Playable.startsWithTalk
    get() = talk.tidy().firstOrNull()?.fromMs == 0L

/** In order, and each apart from the next. */
private fun List<Talk>.tidy(): List<Talk> {
    val tidy = mutableListOf<Talk>()
    for (part in sortedBy { it.fromMs }) {
        val before = tidy.lastOrNull()
        when {
            before != null && part.fromMs <= before.toMs + EDGE_MS ->
                tidy[tidy.lastIndex] = Talk(before.fromMs, maxOf(before.toMs, part.toMs))
            part.fromMs < EDGE_MS -> tidy += Talk(0, part.toMs)
            else -> tidy += part
        }
    }
    return tidy.filter { it.toMs - it.fromMs >= EDGE_MS }
}
