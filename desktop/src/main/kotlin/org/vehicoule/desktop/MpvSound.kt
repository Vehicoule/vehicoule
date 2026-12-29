package org.vehicoule.desktop

import java.lang.foreign.MemorySegment
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.vehicoule.api.Problem
import org.vehicoule.engine.Media
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

private const val POLL_INTERVAL_NS = 500_000_000L

/** Mac sound adapter backed by LGPL libmpv through Java FFM. */
class MpvSound
internal constructor(
    scope: CoroutineScope,
    private val audioOutput: String? = null,
    private val streamWindowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
) : Sound, AutoCloseable {

    constructor(scope: CoroutineScope) : this(scope, audioOutput = null)

    private val _events = MutableSharedFlow<SoundEvent>(extraBufferCapacity = 1024)
    override val events: Flow<SoundEvent> = _events.asSharedFlow()

    internal val playerId = MpvStreams.newPlayerId()
    private val streamsJob = SupervisorJob(scope.coroutineContext[Job])
    private val closed = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val stateLock = Any()
    private var latestLoadSeq = 0L
    private var currentEntryId = -1L
    private var loadedEntryId = -1L
    private var preparedEntryId: Long? = null
    private val entries = HashMap<Long, TrackEntry>()
    private var completedSeek = 0L
    private var inFlightSeek: Long? = null
    private var seekStartedInMpv = false
    private var waitingSeek: PendingSeek? = null
    @Volatile private var mpvHandle: MemorySegment = MemorySegment.NULL
    @Volatile private var eventThread: Thread? = null

    private val commandExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mpv-cmd").apply { isDaemon = true }
    }

    private class TrackEntry(
        val load: Long,
        val stream: MpvStreams.StreamEntry?,
        var prepared: Boolean,
    )

    private data class PendingSeek(val seek: Long, val positionMs: Long, val loadSeq: Long)

    init {
        enqueue { quietly { ensureMpv() } }
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        if (closed.get()) return
        val seq = locked {
            waitingSeek = null
            entries.values.forEach { it.stream?.let { s -> MpvStreams.cancel(s.id) } }
            ++latestLoadSeq
        }
        val clamped = startMs.coerceAtLeast(0L)
        enqueue { if (seq == locked { latestLoadSeq }) loadTrack(seq, load, media, clamped, play) }
    }

    override fun prepare(load: Long, media: Media?) {
        if (closed.get()) return
        val seq = locked { latestLoadSeq }
        enqueue { if (seq == locked { latestLoadSeq }) prepareTrack(seq, load, media) }
    }

    override fun play() = enqueue { Mpv.setPaused(mpvHandle, false) }

    override fun pause() = enqueue { Mpv.setPaused(mpvHandle, true) }

    override fun seek(seek: Long, positionMs: Long) {
        if (closed.get()) return
        locked { waitingSeek = PendingSeek(seek, positionMs.coerceAtLeast(0L), latestLoadSeq) }
        enqueue { dispatchSeek() }
    }

    override fun stop() {
        if (closed.get()) return
        locked {
            latestLoadSeq++
            waitingSeek = null
            entries.values.forEach { it.stream?.let { s -> MpvStreams.cancel(s.id) } }
        }
        enqueue { stopNative() }
    }

    /** Order when closing: stop the event thread, then destroy mpv, then free callbacks. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        MpvStreams.cancelPlayer(playerId)
        streamsJob.cancel()
        commandExecutor.shutdown()
        quietly { commandExecutor.awaitTermination(5, TimeUnit.SECONDS) }

        running.set(false)
        val mpv = mpvHandle
        mpvHandle = MemorySegment.NULL
        val thread = eventThread
        eventThread = null
        if (mpv != MemorySegment.NULL) {
            quietly { Mpv.wakeup(mpv) }
            if (thread != null && Thread.currentThread() !== thread) quietly { thread.join(5_000) }
            quietly { Mpv.terminate(mpv) }
        }
        MpvStreams.removePlayer(playerId)
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(stateLock, block)

    private fun resetTrackLocked(entryId: Long, clearWaiting: Boolean = true) {
        currentEntryId = entryId
        loadedEntryId = -1L
        completedSeek = 0L
        inFlightSeek = null
        seekStartedInMpv = false
        if (clearWaiting) waitingSeek = null
    }

    private fun enqueue(block: () -> Unit) {
        if (closed.get()) return
        try {
            commandExecutor.execute { if (!closed.get()) quietly(block) }
        } catch (_: RejectedExecutionException) {}
    }

    private fun ensureMpv(): MemorySegment {
        val existing = mpvHandle
        if (existing != MemorySegment.NULL) return existing
        val handle = Mpv.openPlayer(playerId, audioOutput)
        mpvHandle = handle
        running.set(true)
        eventThread =
            Thread({ EventLoop(handle).run() }, "mpv-events").apply {
                isDaemon = true
                start()
            }
        return handle
    }

    private fun registerStream(media: Media) =
        if (media.http != null) MpvStreams.register(playerId, media, streamsJob, streamWindowSize)
        else null

    private fun loadTrack(seq: Long, load: Long, media: Media, startMs: Long, play: Boolean) {
        Mpv.rejectMedia(media)?.let {
            stopNative()
            return emit(SoundEvent.Failed(load, it, expired = false))
        }
        val mpv =
            try {
                ensureMpv()
            } catch (_: Throwable) {
                return emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
            }
        Mpv.setFlag(mpv, "pause", !play)

        val stale = mutableListOf<String>()
        var registered: MpvStreams.StreamEntry? = null
        val entryId = locked {
            if (closed.get() || seq != latestLoadSeq) return@locked null
            val stream = registerStream(media)
            val id =
                Mpv.loadfile(mpv, stream?.uri ?: media.location, "replace", stream != null, startMs)
            if (id == null) {
                stream?.let { stale += it.id }
                return@locked -1L
            }
            entries.keys.toList().forEach { oldId ->
                if (oldId != id) entries.remove(oldId)?.stream?.let { stale += it.id }
            }
            entries[id] = TrackEntry(load, stream, prepared = false)
            preparedEntryId = null
            resetTrackLocked(id, clearWaiting = waitingSeek?.loadSeq != seq)
            registered = stream
            id
        }
        stale.forEach(MpvStreams::unregister)
        if (entryId == null) return
        if (entryId < 0L) return emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
        if (seq != locked { latestLoadSeq }) registered?.let { MpvStreams.cancel(it.id) }
        Mpv.wakeup(mpv)
    }

    private fun prepareTrack(seq: Long, load: Long, media: Media?) {
        val mpv = mpvHandle
        if (mpv == MemorySegment.NULL) return
        locked {
                val oldId = preparedEntryId.also { preparedEntryId = null }
                if (oldId != null && entries[oldId]?.prepared == true)
                    entries.remove(oldId)?.stream?.id
                else null
            }
            ?.let(MpvStreams::unregister)
        Mpv.command(mpv, "playlist-clear")
        if (media == null || Mpv.rejectMedia(media) != null) return

        var orphan: String? = null
        locked {
            if (closed.get() || seq != latestLoadSeq || currentEntryId < 0L) return@locked
            val stream = registerStream(media)
            val id = Mpv.loadfile(mpv, stream?.uri ?: media.location, "append", stream != null)
            if (id == null) orphan = stream?.id
            else {
                entries[id] = TrackEntry(load, stream, prepared = true)
                preparedEntryId = id
            }
        }
        if (orphan != null) MpvStreams.unregister(orphan)
    }

    private fun dispatchSeek() {
        val mpv = mpvHandle
        if (mpv == MemorySegment.NULL) return
        val next = locked {
            if (inFlightSeek != null || currentEntryId < 0L || loadedEntryId != currentEntryId)
                return
            val pending = waitingSeek?.also { waitingSeek = null } ?: return
            if (pending.loadSeq != latestLoadSeq) return
            inFlightSeek = pending.seek
            seekStartedInMpv = false
            pending
        }
        if (Mpv.seekAbsolute(mpv, next.positionMs) < 0) {
            locked {
                if (inFlightSeek == next.seek) {
                    inFlightSeek = null
                    seekStartedInMpv = false
                }
            }
        } else Mpv.wakeup(mpv)
    }

    private fun stopNative() {
        val stale = locked {
            entries.values
                .mapNotNull { it.stream?.id }
                .also {
                    entries.clear()
                    preparedEntryId = null
                    resetTrackLocked(-1L)
                }
        }
        stale.forEach(MpvStreams::unregister)
        Mpv.stop(mpvHandle)
    }

    private inner class EventLoop(private val mpv: MemorySegment) {
        private var activeEntryId = -1L
        private var activeLoad = -1L
        private var restarted = false
        private var paused = false
        private var pausedForCache = false
        private var emittedLengthMs: Long? = null
        private var lastPlaying: Boolean? = null
        private var lastMovedSeek = -1L
        private var lastMovedNs = 0L
        private var stalled = false

        fun run() {
            while (running.get()) {
                val timeout =
                    if (!isActivelyPlaying()) Mpv.WAIT_FOREVER
                    else
                        ((lastMovedNs + POLL_INTERVAL_NS) - System.nanoTime()).coerceAtLeast(
                            10_000_000L,
                        ) / 1e9
                when (val ev = Mpv.nextEvent(mpv, timeout)) {
                    Mpv.Event.Shutdown -> return
                    Mpv.Event.None -> Unit
                    is Mpv.Event.StartFile -> onStartFile(ev.entryId)
                    Mpv.Event.FileLoaded -> onFileLoaded()
                    Mpv.Event.Seek -> locked { if (inFlightSeek != null) seekStartedInMpv = true }
                    Mpv.Event.PlaybackRestart -> onPlaybackRestart()
                    is Mpv.Event.PropertyFlag -> onPropertyFlag(ev.id, ev.value)
                    is Mpv.Event.PropertyDouble ->
                        if (ev.id == Mpv.PROP_DURATION) emitLength(ev.value)
                    is Mpv.Event.EndFile -> onEndFile(ev)
                }
                if (isActivelyPlaying() && System.nanoTime() - lastMovedNs >= POLL_INTERVAL_NS) {
                    emitMoved(locked { completedSeek }, playing = true)
                }
            }
        }

        private fun isActivelyPlaying() =
            activeEntryId >= 0L && restarted && !paused && !pausedForCache && !seekPending()

        private fun seekPending() = locked { inFlightSeek != null || waitingSeek != null }

        private fun resetActive(entryId: Long = -1L, load: Long = -1L) {
            activeEntryId = entryId
            activeLoad = load
            restarted = false
            emittedLengthMs = null
            lastPlaying = null
            lastMovedSeek = -1L
            lastMovedNs = 0L
            stalled = false
        }

        private fun emitLength(seconds: Double?) {
            if (activeEntryId < 0L || seconds == null || !seconds.isFinite() || seconds <= 0.0)
                return
            val ms = (seconds * 1000.0).toLong()
            if (ms > 0L && ms != emittedLengthMs) {
                emittedLengthMs = ms
                emit(SoundEvent.Length(activeLoad, ms))
            }
        }

        private fun emitMoved(seek: Long, playing: Boolean) {
            lastPlaying = playing
            lastMovedSeek = seek
            lastMovedNs = System.nanoTime()
            emit(SoundEvent.Moved(activeLoad, seek, Mpv.timePosMs(mpv), playing))
        }

        private fun emitStalled() {
            if (stalled) return
            stalled = true
            lastPlaying = false
            emit(SoundEvent.Stalled(activeLoad))
        }

        private fun onStartFile(entryId: Long) {
            var startedPrepared = false
            val load = locked {
                val entry = entries[entryId] ?: return@locked null
                if (entry.prepared) {
                    entry.prepared = false
                    if (preparedEntryId == entryId) preparedEntryId = null
                    resetTrackLocked(entryId)
                    startedPrepared = true
                }
                entry.load
            }
            resetActive(if (load == null) -1L else entryId, load ?: -1L)
            if (load == null) return
            paused = Mpv.flag(mpv, "pause") ?: false
            pausedForCache = Mpv.flag(mpv, "paused-for-cache") ?: false
            if (startedPrepared) emit(SoundEvent.Started(load))
        }

        private fun onFileLoaded() {
            if (activeEntryId < 0L) return
            emitLength(Mpv.double(mpv, "duration"))
            if (
                locked {
                    activeEntryId == currentEntryId &&
                        run {
                            loadedEntryId = activeEntryId
                            waitingSeek != null && inFlightSeek == null
                        }
                }
            ) {
                return enqueue { dispatchSeek() }
            }
            paused = Mpv.flag(mpv, "pause") ?: paused
            if (paused && lastPlaying != false) emitMoved(locked { completedSeek }, playing = false)
        }

        private fun onPlaybackRestart() {
            if (activeEntryId < 0L) return
            restarted = true
            emitLength(Mpv.double(mpv, "duration"))
            var dispatchNext = false
            var suppress = false
            val seek = locked {
                if (inFlightSeek != null && !seekStartedInMpv) suppress = true
                else {
                    inFlightSeek?.let {
                        completedSeek = it
                        inFlightSeek = null
                        seekStartedInMpv = false
                    }
                    if (waitingSeek != null) {
                        dispatchNext = true
                        suppress = true
                    }
                }
                completedSeek
            }
            if (dispatchNext) enqueue { dispatchSeek() }
            if (suppress) return
            paused = Mpv.flag(mpv, "pause") ?: paused
            pausedForCache = Mpv.flag(mpv, "paused-for-cache") ?: pausedForCache
            if (pausedForCache && !paused) emitStalled()
            else {
                stalled = false
                emitMoved(seek, playing = !paused)
            }
        }

        private fun onPropertyFlag(id: Long, value: Boolean?) {
            if (value == null) return
            if (id == Mpv.PROP_PAUSE) {
                paused = value
                val ready =
                    activeEntryId >= 0L && (restarted || locked { loadedEntryId == activeEntryId })
                if (!ready || seekPending()) return
                val seek = locked { completedSeek }
                when {
                    paused -> {
                        stalled = false
                        if (lastPlaying != false || lastMovedSeek != seek)
                            emitMoved(seek, playing = false)
                    }
                    pausedForCache -> emitStalled()
                    restarted && lastPlaying != true -> emitMoved(seek, playing = true)
                }
            } else if (id == Mpv.PROP_PAUSED_FOR_CACHE) {
                pausedForCache = value
                if (activeEntryId < 0L || paused) return
                if (pausedForCache) emitStalled()
                else if (stalled) {
                    stalled = false
                    if (restarted && !seekPending())
                        emitMoved(locked { completedSeek }, playing = true)
                }
            }
        }

        private fun onEndFile(ev: Mpv.Event.EndFile) {
            var entry: TrackEntry? = null
            var hasPrepared = false
            var endedSeek = 0L
            locked {
                entry = entries.remove(ev.entryId)
                if (preparedEntryId == ev.entryId) preparedEntryId = null
                hasPrepared = preparedEntryId != null
                endedSeek =
                    if (inFlightSeek != null && seekStartedInMpv && waitingSeek == null)
                        inFlightSeek!!
                    else completedSeek
                if (ev.entryId == currentEntryId && !hasPrepared) resetTrackLocked(-1L)
            }
            entry?.stream?.let { MpvStreams.unregister(it.id) }
            if (ev.entryId == activeEntryId) resetActive()
            val finished = entry ?: return
            val failure = finished.stream?.failure()
            fun fail(problem: Problem, expired: Boolean = false, forceStop: Boolean = false) {
                if (hasPrepared || forceStop) enqueue { stopNative() }
                emit(SoundEvent.Failed(finished.load, problem, expired))
            }
            when (ev.reason) {
                Mpv.END_EOF ->
                    if (failure != null) fail(failure.problem, failure.expired)
                    else if (!hasPrepared) emit(SoundEvent.Ended(finished.load, endedSeek))
                Mpv.END_ERROR ->
                    if (!(failure == null && finished.stream?.isCancelled == true)) {
                        fail(failure?.problem ?: Problem.UNAVAILABLE, failure?.expired ?: false)
                    }
                Mpv.END_REDIRECT -> fail(Problem.UNAVAILABLE, forceStop = true)
            }
        }
    }

    private fun emit(event: SoundEvent) {
        _events.tryEmit(event)
    }

    internal fun entryCountForTest() = locked { entries.size }

    internal fun streamEntryCountForTest() = MpvStreams.entryCountForTest(playerId)

    internal fun streamSessionCountForTest() = MpvStreams.sessionCountForTest(playerId)
}
