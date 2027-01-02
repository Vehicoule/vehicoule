package org.vehicoule.desktop

import java.lang.foreign.MemorySegment
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.vehicoule.api.Problem
import org.vehicoule.engine.Media
import org.vehicoule.engine.ReadFailure
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

/** Mac sound adapter backed by LGPL libmpv through Java FFM. */
class MpvSound
internal constructor(
    private val audioOutput: String? = null,
    private val streamWindowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
) : Sound, AutoCloseable {

    constructor() : this(audioOutput = null)

    private val _events = Channel<SoundEvent>(Channel.UNLIMITED)
    override val events: Flow<SoundEvent> = _events.receiveAsFlow()

    private val playerId = MpvStreams.newPlayerId()
    private val closed = AtomicBoolean(false)
    private val stateLock = Any()
    private var latestLoadSeq = 0L
    private var currentEntryId = -1L
    private var loadedEntryId = -1L
    private var preparedEntryId = -1L
    private val entries = HashMap<Long, TrackEntry>()
    private var completedSeek = 0L
    private var inFlightSeek: Long? = null
    private var seekStartedInMpv = false
    private var waitingSeek: PendingSeek? = null
    /** The last place told or asked: mpv has none while its last sounds are heard. */
    private var knownMs = 0L
    /** Set while the prepared one is being opened: the end of the track before, not told yet. */
    private var endedBefore: SoundEvent.Ended? = null
    /** The skip that waits for its turn: a seek is already for the one it goes to. */
    private var skippingTo: Long? = null

    internal val commandExecutor = Executors.newSingleThreadExecutor {
        thread(false, true, name = "mpv-cmd") { it.run() }
    }
    // Only for the command thread, which creates mpv and destroys it.
    private var mpvHandle: MemorySegment = MemorySegment.NULL
    private var eventThread: Thread? = null

    init {
        enqueue { ensureMpv() }
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        val seq = supersede()
        enqueue { loadTrack(seq, load, media, startMs.coerceAtLeast(0L), play) }
    }

    override fun prepare(load: Long, media: Media?) {
        val seq = locked { latestLoadSeq }
        enqueue { prepareTrack(seq, load, media) }
    }

    override fun skip(load: Long) {
        locked {
            waitingSeek = null
            endedBefore = null
            skippingTo = load
            // Unblocks mpv if the track before waits for the network.
            entries.values.forEach { if (it.load != load) it.stream?.cancel() }
        }
        enqueue { skipTo(load) }
    }

    override fun play() = enqueue { Mpv.setPaused(mpvHandle, false) }

    override fun pause() = enqueue { Mpv.setPaused(mpvHandle, true) }

    override fun seek(seek: Long, positionMs: Long) {
        locked { waitingSeek = PendingSeek(seek, positionMs.coerceAtLeast(0L)) }
        enqueue { dispatchSeek() }
    }

    override fun stop() {
        supersede()
        enqueue { stopNative() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        MpvStreams.cancelPlayer(playerId)
        commandExecutor.execute { Mpv.closePlayer(mpvHandle, eventThread, playerId) }
        commandExecutor.shutdown()
        try {
            commandExecutor.awaitTermination(5, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(stateLock, block)

    /** What was asked before no longer counts. Unblocks mpv if it waits for the network. */
    private fun supersede(): Long = locked {
        waitingSeek = null
        endedBefore = null
        entries.values.forEach { it.stream?.cancel() }
        ++latestLoadSeq
    }

    /** The waiting seek stays: it was asked after what brings us here. */
    private fun resetTrackLocked(entryId: Long) {
        currentEntryId = entryId
        loadedEntryId = -1L
        completedSeek = 0L
        knownMs = 0L
        inFlightSeek = null
        seekStartedInMpv = false
    }

    private fun forgetTracksLocked() {
        entries.values.forEach { track -> track.stream?.let { MpvStreams.unregister(it.id) } }
        entries.clear()
        preparedEntryId = -1L
        resetTrackLocked(-1L)
    }

    /** The prepared one is no longer wanted, or not before a seek: the track before just ends. */
    private fun cancelTakeover(): Boolean {
        locked {
            if (skippingTo != null) return false
            val ended = endedBefore ?: return false
            endedBefore = null
            waitingSeek = null
            forgetTracksLocked()
            emit(ended)
        }
        enqueue { if (locked { entries.isEmpty() }) Mpv.stop(mpvHandle) }
        return true
    }

    private fun enqueue(block: () -> Unit) {
        try {
            commandExecutor.execute { if (!closed.get()) quietly(block) }
        } catch (_: RejectedExecutionException) {
            // Closed.
        }
    }

    private fun ensureMpv(): MemorySegment {
        if (mpvHandle != MemorySegment.NULL) return mpvHandle
        val handle = Mpv.openPlayer(playerId, audioOutput)
        mpvHandle = handle
        eventThread = thread(isDaemon = true, name = "mpv-events") { EventLoop(handle).run() }
        return handle
    }

    /** Null when mpv refuses it. */
    private fun openLocked(
        seq: Long,
        load: Long,
        media: Media,
        mode: String,
        startMs: Long = 0L,
    ): Long? {
        val stream =
            if (media.http == null) null else MpvStreams.register(playerId, media, streamWindowSize)
        // Closed just before, nobody else would end it.
        if (closed.get()) return null.also { stream?.let { MpvStreams.unregister(it.id) } }
        val uri = stream?.uri ?: media.location
        val id = Mpv.loadfile(mpvHandle, uri, mode, startMs)
        if (id != null) entries[id] = TrackEntry(load, seq, stream)
        else stream?.let { MpvStreams.unregister(it.id) }
        return id
    }

    private fun loadTrack(seq: Long, load: Long, media: Media, startMs: Long, play: Boolean) {
        if (seq != locked { latestLoadSeq }) return
        val rejected = Mpv.rejectMedia(media)
        val opened =
            rejected == null &&
                try {
                    val mpv = ensureMpv()
                    locked {
                        if (seq != latestLoadSeq) return
                        forgetTracksLocked()
                        if (!play) Mpv.setFlag(mpv, "pause", true)
                        val id = openLocked(seq, load, media, "replace", startMs)
                        // Only now, or the track before would wake.
                        if (id != null && play) Mpv.setFlag(mpv, "pause", false)
                        currentEntryId = id ?: -1L
                        knownMs = startMs
                        id != null
                    }
                } catch (_: Throwable) {
                    false
                }
        if (opened) return Mpv.wakeup(mpvHandle)
        stopNative()
        emit(SoundEvent.Failed(load, rejected ?: Problem.UNAVAILABLE, expired = false))
    }

    private fun prepareTrack(seq: Long, load: Long, media: Media?) {
        if (mpvHandle == MemorySegment.NULL || seq != locked { latestLoadSeq }) return
        if (cancelTakeover()) return
        val rejected = media?.let(Mpv::rejectMedia)
        val refused = locked {
            entries.remove(preparedEntryId)?.stream?.let { MpvStreams.unregister(it.id) }
            preparedEntryId = -1L
            Mpv.command(mpvHandle, "playlist-clear")
            if (media == null || seq != latestLoadSeq || currentEntryId < 0L) return
            // It also plays if the track before has just ended.
            val id = if (rejected == null) openLocked(seq, load, media, "append-play") else null
            preparedEntryId = id ?: -1L
            id == null
        }
        if (refused) emit(SoundEvent.Failed(load, rejected ?: Problem.UNAVAILABLE, expired = false))
    }

    private fun skipTo(load: Long) {
        val prepared = locked {
            // The track before may have ended since, and a seek is now for this one.
            endedBefore = null
            if (skippingTo == load) skippingTo = null
            (entries[preparedEntryId]?.load == load).also {
                if (it) resetTrackLocked(preparedEntryId)
                if (it) preparedEntryId = -1L
            }
        }
        // Nothing follows it: mpv ignores this when it went there by itself.
        if (prepared) Mpv.command(mpvHandle, "playlist-next")
        if (locked { entries[currentEntryId]?.load == load }) return Mpv.setPaused(mpvHandle, false)
        stopNative()
        emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
    }

    private fun dispatchSeek() {
        if (locked { waitingSeek != null } && cancelTakeover()) return
        val next = locked {
            val track = entries[currentEntryId]
            if (track?.seq != latestLoadSeq || loadedEntryId != currentEntryId) return
            if (inFlightSeek != null) return
            val pending = waitingSeek ?: return
            waitingSeek = null
            inFlightSeek = pending.seek
            knownMs = pending.positionMs
            seekStartedInMpv = false
            pending
        }
        if (Mpv.seekAbsolute(mpvHandle, next.positionMs) < 0) {
            // mpv refuses while the track ends: its Ended then carries an older number.
            locked {
                if (inFlightSeek != next.seek || loadedEntryId < 0L) return@locked
                inFlightSeek = null
                if (waitingSeek == null) waitingSeek = next
            }
        }
        Mpv.wakeup(mpvHandle)
    }

    private fun stopNative() {
        locked { forgetTracksLocked() }
        Mpv.stop(mpvHandle)
    }

    private inner class EventLoop(private val mpv: MemorySegment) {
        private var activeEntryId = -1L
        private var activeLoad = -1L
        /** The prepared one is being opened: nobody knows yet. */
        private var takingOver = false
        private var silence: Takeover? = null
        private var restarted = false
        private var paused = false
        private var pausedForCache = false
        private var emittedLengthMs: Long? = null
        private var lastPlaying: Boolean? = null
        private var lastMovedSeek = -1L
        private var lastMovedNs = 0L
        private var stalled = false

        fun run() {
            while (!closed.get()) {
                val due =
                    silence?.stallNs
                        ?: (lastMovedNs + POLL_INTERVAL_NS).takeIf { isActivelyPlaying() }
                val timeout =
                    if (due == null) Mpv.WAIT_FOREVER
                    else (due - System.nanoTime()).coerceAtLeast(10_000_000L) / 1e9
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
                tellSilence()
                if (isActivelyPlaying() && System.nanoTime() - lastMovedNs >= POLL_INTERVAL_NS) {
                    emitMoved(locked { completedSeek }, playing = true)
                }
            }
        }

        /** The next one is slow to open. First what sounded until the end. */
        private fun tellSilence() {
            val late = silence ?: return
            locked {
                if (endedBefore === late.ended) {
                    if (System.nanoTime() < late.stallNs) return
                    val (load, seek) = late.ended
                    if (late.endMs != null) emit(SoundEvent.Moved(load, seek, late.endMs, true))
                    emit(SoundEvent.Stalled(load))
                }
            }
            silence = null
        }

        /** Open, and not replaced since. */
        private fun isOpen() = locked {
            activeEntryId >= 0L && activeEntryId == currentEntryId && activeEntryId == loadedEntryId
        }

        private fun isActivelyPlaying() =
            restarted && !paused && !pausedForCache && isOpen() && !seekPending()

        private fun seekPending() = locked { inFlightSeek != null || waitingSeek != null }

        private fun resetActive() {
            activeEntryId = -1L
            activeLoad = -1L
            restarted = false
            emittedLengthMs = null
            lastPlaying = null
            lastMovedSeek = -1L
            lastMovedNs = 0L
            stalled = false
        }

        private fun emitLength(seconds: Double?) {
            if (seconds == null || !seconds.isFinite() || seconds <= 0.0 || !isOpen()) return
            val ms = (seconds * 1000.0).toLong()
            if (ms > 0L && ms != emittedLengthMs) {
                emittedLengthMs = ms
                emit(SoundEvent.Length(activeLoad, ms))
            }
        }

        private fun emitMoved(seek: Long, playing: Boolean) {
            lastMovedNs = System.nanoTime()
            val nowMs = Mpv.timePosMs(mpv)
            val positionMs = locked {
                (nowMs ?: knownMs).also { if (inFlightSeek == null) knownMs = it }
            }
            lastPlaying = playing
            lastMovedSeek = seek
            emit(SoundEvent.Moved(activeLoad, seek, positionMs, playing))
        }

        private fun emitStalled() {
            if (stalled) return
            stalled = true
            lastPlaying = false
            emit(SoundEvent.Stalled(activeLoad))
        }

        private fun onStartFile(entryId: Long) {
            resetActive()
            takingOver = false
            val entry = locked {
                if (entryId == preparedEntryId) {
                    preparedEntryId = -1L
                    resetTrackLocked(entryId)
                    takingOver = true
                }
                entries[entryId]
            }
            if (entry == null) {
                // Forgotten too late, or replaced.
                tellEndedBefore()
                return stopUnknown()
            }
            activeEntryId = entryId
            activeLoad = entry.load
            paused = Mpv.flag(mpv, "pause") ?: false
            pausedForCache = Mpv.flag(mpv, "paused-for-cache") ?: false
        }

        private fun tellEndedBefore() = locked {
            endedBefore?.let(::emit)
            endedBefore = null
        }

        /** When mpv plays something that is none of ours, like what follows a track that failed. */
        private fun stopUnknown() {
            locked {
                if (currentEntryId in entries) return
                forgetTracksLocked()
            }
            enqueue { if (locked { entries.isEmpty() }) Mpv.stop(mpvHandle) }
        }

        private fun onFileLoaded() {
            locked {
                if (activeEntryId < 0L || activeEntryId != currentEntryId) return
                // Asked for the track before.
                if (waitingSeek != null && cancelTakeover()) return
                loadedEntryId = activeEntryId
                endedBefore = null
            }
            if (takingOver) emit(SoundEvent.Started(activeLoad))
            takingOver = false
            emitLength(Mpv.double(mpv, "duration"))
            if (locked { waitingSeek != null }) return enqueue { dispatchSeek() }
            paused = Mpv.flag(mpv, "pause") ?: paused
            if (paused && lastPlaying != false) emitMoved(locked { completedSeek }, playing = false)
        }

        private fun onPlaybackRestart() {
            if (!isOpen()) return
            restarted = true
            emitLength(Mpv.double(mpv, "duration"))
            val another = locked {
                // Not yet the one that was asked.
                if (inFlightSeek != null && !seekStartedInMpv) return
                completedSeek = inFlightSeek ?: completedSeek
                inFlightSeek = null
                seekStartedInMpv = false
                waitingSeek != null
            }
            if (another) return enqueue { dispatchSeek() }
            paused = Mpv.flag(mpv, "pause") ?: paused
            pausedForCache = Mpv.flag(mpv, "paused-for-cache") ?: pausedForCache
            if (pausedForCache && !paused) emitStalled()
            else {
                stalled = false
                emitMoved(locked { completedSeek }, playing = !paused)
            }
        }

        private fun onPropertyFlag(id: Long, value: Boolean?) {
            if (value == null) return
            if (id == Mpv.PROP_PAUSE) {
                paused = value
                if (!isOpen() || seekPending()) return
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
                if (!isOpen() || paused) return
                if (pausedForCache) emitStalled()
                else if (stalled) {
                    stalled = false
                    if (restarted && !seekPending())
                        emitMoved(locked { completedSeek }, playing = true)
                }
            }
        }

        private fun onEndFile(ev: Mpv.Event.EndFile) {
            val endMs = emittedLengthMs.takeIf {
                ev.entryId == activeEntryId && lastPlaying == true
            }
            if (ev.entryId == activeEntryId) resetActive()
            var endedSeek = 0L
            var followed = false
            var seekLost = false
            val entry =
                locked {
                    seekLost = waitingSeek != null || inFlightSeek != null && !seekStartedInMpv
                    endedSeek =
                        inFlightSeek?.takeIf { seekStartedInMpv && waitingSeek == null }
                            ?: completedSeek
                    followed = preparedEntryId >= 0L
                    if (ev.entryId == currentEntryId) {
                        loadedEntryId = -1L
                        if (!followed) resetTrackLocked(-1L)
                    }
                    entries.remove(ev.entryId)
                } ?: return
            val stream = entry.stream
            // Before it is unregistered, which cancels it too.
            val replaced = stream?.isCancelled == true
            val failure = stream?.failure()
            stream?.let { MpvStreams.unregister(it.id) }
            if (replaced || ev.reason !in Mpv.ENDED_BY_ITSELF) return
            if (ev.reason == Mpv.END_EOF && failure == null) {
                locked {
                    if (entry.seq != latestLoadSeq) return
                    silence = Takeover(SoundEvent.Ended(entry.load, endedSeek), endMs)
                    endedBefore = silence?.ended
                }
                if (!followed) tellEndedBefore() else if (seekLost) cancelTakeover()
                return
            }
            stopUnknown()
            val why = failure ?: ReadFailure(Problem.UNAVAILABLE)
            emit(SoundEvent.Failed(entry.load, why.problem, why.expired))
            tellEndedBefore()
        }
    }

    private fun emit(event: SoundEvent) {
        _events.trySend(event)
    }

    /** Tracks, streams, open streams. */
    internal fun countsForTest() =
        listOf(locked { entries.size }) + MpvStreams.countsForTest(playerId)
}
