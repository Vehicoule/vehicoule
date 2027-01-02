package org.vehicoule.engine.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.vehicoule.api.Problem
import org.vehicoule.engine.Media
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

/** Like Media3 or [mpv], in virtual time. Commands and events take a moment to arrive. */
internal class LifelikeSound(
    private val scope: CoroutineScope,
    private val time: () -> Long,
    private val mpv: Boolean,
) : Sound {
    class Track(val load: Long, val item: String)

    override val events = MutableSharedFlow<SoundEvent>(extraBufferCapacity = 512)
    private val commands = Channel<Pair<Long, () -> Unit>>(Channel.UNLIMITED)
    private val outgoing = Channel<Pair<Long, SoundEvent>>(Channel.UNLIMITED)
    private var work: Job? = null
    private var ready = false
    private var ended = false
    private var wantsPlay = false
    private var seek = 0L
    private var atMs = 0L
    private var sinceMs = 0L
    private var lastLoad = 0L
    var current: Track? = null
    var prepared: Track? = null
    var numbersGrow = true

    val audible
        get() = ready && wantsPlay

    val positionMs
        get() = atMs + if (audible) time() - sinceMs else 0

    init {
        scope.launch { for ((due, command) in commands) delay(due - time()).also { command() } }
        scope.launch {
            for ((due, event) in outgoing) delay(due - time()).also { events.tryEmit(event) }
        }
    }

    private fun ask(command: () -> Unit) {
        commands.trySend(time() + 1 to command)
    }

    private fun tell(event: SoundEvent) {
        outgoing.trySend(time() + 1 to event)
    }

    private fun moved() = tell(SoundEvent.Moved(current!!.load, seek, positionMs, audible))

    private fun numbered(load: Long) {
        numbersGrow = numbersGrow && load > lastLoad
        lastLoad = load
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        numbered(load)
        ask {
            current = Track(load, media.location)
            prepared = null
            wantsPlay = play
            seek = 0
            buffer(startMs, 40)
        }
    }

    override fun prepare(load: Long, media: Media?) {
        numbered(load)
        ask {
            prepared = media?.takeIf { current != null && !ended }?.let { Track(load, it.location) }
        }
    }

    override fun skip(load: Long) = ask {
        val next = prepared
        when (load) {
            next?.load -> {
                current = next
                prepared = null
                wantsPlay = true
                seek = 0
                buffer(0, 5)
            }
            current?.load -> resumeNow()
            else -> tell(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
        }
    }

    override fun play() = ask { resumeNow() }

    private fun resumeNow() {
        if (current != null && !audible) {
            wantsPlay = true
            if (ready) sounds()
        }
    }

    override fun pause() = ask { interrupt() }

    /** Also a call, or a headset pulled out. */
    fun interrupt() {
        val before = audible
        atMs = positionMs
        wantsPlay = false
        if (before) moved()
    }

    override fun seek(seek: Long, positionMs: Long) = ask {
        // Once its file has ended, mpv has nothing to seek in.
        if (current != null && !(mpv && ended)) {
            this.seek = seek
            buffer(positionMs, 40)
        }
    }

    override fun stop() = ask {
        work?.cancel()
        current = null
        prepared = null
        ready = false
    }

    fun stall() {
        if (!audible) return
        tell(SoundEvent.Stalled(current!!.load))
        buffer(positionMs, 700)
    }

    fun fail() {
        val track = current?.takeIf { !ended } ?: return
        work?.cancel()
        atMs = positionMs
        ready = false
        prepared = null
        tell(SoundEvent.Failed(track.load, Problem.UNAVAILABLE, expired = false))
    }

    private fun buffer(positionMs: Long, ms: Long) {
        atMs = positionMs.coerceAtMost(LENGTH)
        ready = false
        ended = false
        work?.cancel()
        work = scope.launch {
            delay(ms)
            ready = true
            // At its very end, a paused track has ended for Media3 only.
            if (atMs == LENGTH && (wantsPlay || (!mpv && prepared == null))) end()
            else if (wantsPlay) sounds() else moved()
        }
    }

    private fun sounds() {
        sinceMs = time()
        moved()
        work?.cancel()
        work = scope.launch {
            while (true) {
                delay(minOf(500, LENGTH - positionMs))
                if (!audible) return@launch
                if (positionMs >= LENGTH) return@launch end()
                moved()
            }
        }
    }

    private fun end() {
        val next = prepared
        atMs = if (next == null) LENGTH else 0
        if (next == null) {
            ready = false
            ended = true
            return tell(SoundEvent.Ended(current!!.load, seek))
        }
        current = next
        prepared = null
        seek = 0
        tell(SoundEvent.Started(next.load))
        sounds()
    }

    companion object {
        const val LENGTH = 40_000L
    }
}
