package org.vehicoule.engine.playback

import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

/** Opens, loads, seeks and follows the current entry, and drops the events of another one. */
internal class Transport(
    private val opener: Opener,
    private val sound: Sound,
    private val store: SessionStore,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val elapsed: () -> Long,
    private val host: TransportHost,
) {
    var status: Status = Status.STOPPED
    var durationMs: Long? = null

    val clock = PlayClock(elapsed)
    private val talk = TalkSkipper(scope, host::post, { durationMs }, ::jumpTo)
    private var nextLoadId = 0L
    var activeLoad = 0L
        private set

    private var currentExpiresAtMs: Long? = null
    private var nextSeekId = 0L
    private var expectedSeek = 0L
    private var pendingSeekMs: Long? = null
    var wantPlay = false
        private set

    /** Since when the music is silent though nobody asked for it: it may go on by itself. */
    var stoppedAtMs: Long? = null
    private var isBack = false

    /** The user's last play or pause, while the events of the sound may still be older than it. */
    private var asked: Boolean? = null
    private var opening = false
    private var openingStartMs = 0L
    private var openToken = 0L
    private var openJob: Job? = null
    private var retryJob: Job? = null
    val saves = SavePace(elapsed)

    val failures = FailurePolicy()
    val startGate = StartGate()
    val tracker = PlayTracker(store)

    fun nextLoadId(): Long = ++nextLoadId

    fun currentPositionMs(): Long = clock.nowMs()

    fun sinceStartMs(): Long = talk.sinceStartMs(currentPositionMs())

    fun remainingMs(explicitPosMs: Long? = null): Long? {
        val pos = explicitPosMs ?: currentPositionMs()
        return durationMs?.let { (it - pos - talk.aheadMs(pos)).coerceAtLeast(0L) }
    }

    private fun setClock(positionMs: Long, speed: Float) {
        if (speed == 0f) talk.stop()
        clock.set(positionMs, speed)
    }

    /** Leaves the entry. [failed]: the next one plays because this one cannot. */
    fun finalizeTrack(naturalEnd: Boolean, failed: Boolean = false) {
        if (!failed) failures.report(null)
        tracker.onLeave(naturalEnd, durationMs, store::submitSide)
        if (!naturalEnd && !startGate.active) {
            tracker.saveProgress(currentPositionMs(), durationMs, now(), store::submitSide)
        }
    }

    private fun cancelOpen() {
        openJob?.cancel()
        openJob = null
        retryJob?.cancel()
        retryJob = null
        openToken++
        opening = false
        host.clearPrep()
    }

    private fun resetLoad() {
        activeLoad = 0L
        pendingSeekMs = null
        currentExpiresAtMs = null
    }

    fun clearActivePlayback(
        newStatus: Status,
        posMs: Long = 0L,
        stopSound: Boolean = false,
        saved: LoadedSession? = null,
    ) {
        val item = host.playQueue.currentEntry?.item
        cancelOpen()
        resetLoad()
        wantPlay = false
        startGate.clear()
        talk.reset()
        status = newStatus
        durationMs = saved?.durationMs ?: item?.durationMs
        setClock(saved?.positionMs ?: posMs, 0f)
        tracker.reset(item, saved?.listen)
        if (stopSound) runSound { sound.stop() }
    }

    fun acceptStarted(load: Long, item: Item, playable: Playable?) {
        activeLoad = load
        currentExpiresAtMs = playable?.expiresAtMs
        expectedSeek = 0L
        opening = false
        startGate.clear()
        failures.resetRetries()
        failures.resetConsecutive()
        status = if (wantPlay) Status.PLAYING else Status.PAUSED
        durationMs = item.durationMs
        setClock(0L, if (wantPlay) 1f else 0f)
        talk.reset(playable?.talk.orEmpty())
        if (wantPlay) talk.follow(0L)
        tracker.reset(item)
        tracker.onStarted()
    }

    fun beginOpen(
        startMs: Long = 0L,
        play: Boolean = true,
        fresh: Boolean = false,
        resetRetries: Boolean = true,
        resetTracker: Boolean = true,
        ready: Ready? = null,
    ) {
        val cur = host.playQueue.currentEntry ?: return
        cancelOpen()
        // What is shown is not what sounds any more.
        if (activeLoad != 0L && ready == null) runSound { sound.pause() }
        resetLoad()
        expectedSeek = 0L
        wantPlay = play
        if (play) asked = null
        isBack = false
        opening = true
        openingStartMs = startMs.coerceAtLeast(0L)
        if (resetRetries) failures.resetRetries()
        if (resetTracker) talk.reset()
        if (resetTracker) tracker.reset(cur.item) else tracker.onGap()
        startGate.clear()
        if (resetTracker) durationMs = cur.item.durationMs
        status = if (play) Status.LOADING else Status.PAUSED
        setClock(openingStartMs, 0f)
        if (ready != null) return loadMedia(ready.playable, openingStartMs, play, ready.load)
        host.publish()

        val token = ++openToken
        val entryId = cur.id
        host.clearPrepCooldown(entryId)
        openJob = scope.launch {
            val answer =
                try {
                    opener.open(cur.item, fresh)
                } catch (_: Throwable) {
                    ensureActive()
                    Answer.Failed(Problem.PLUGIN_FAILED)
                }
            host.post { onOpenDone(token, entryId, answer) }
        }
    }

    private fun onOpenDone(token: Long, entryId: EntryId, answer: Answer<Playable>) {
        if (token != openToken || host.playQueue.currentEntry?.id != entryId) return
        opening = false
        when (answer) {
            is Answer.Failed -> handleRealFailure(answer.problem, openingStartMs)
            is Answer.Ok -> {
                val playable = answer.value
                val expires = playable.expiresAtMs
                if (expires != null && expires <= now()) {
                    if (failures.canRefreshExpired()) {
                        beginOpen(openingStartMs, wantPlay, fresh = true, false, false)
                    } else {
                        handleRealFailure(Problem.UNAVAILABLE, openingStartMs)
                    }
                } else {
                    loadMedia(playable, openingStartMs, wantPlay)
                }
            }
        }
    }

    /** [prepared]: the load under which the sound has it already, or 0. */
    private fun loadMedia(playable: Playable, fromMs: Long, play: Boolean, prepared: Long = 0L) {
        val startMs = talk.opened(playable.talk, fromMs)
        val load = if (prepared != 0L) prepared else nextLoadId()
        activeLoad = load
        currentExpiresAtMs = playable.expiresAtMs
        expectedSeek = 0L
        wantPlay = play
        opening = false
        if (startMs > 0L) startGate.arm(startMs) else startGate.clear()
        status = if (play) Status.LOADING else Status.PAUSED
        setClock(startMs, 0f)
        host.publish()
        val accepted = runSound {
            if (prepared != 0L) sound.skip(load)
            else sound.load(load, playable.media, startMs, play)
        }
        if (!accepted) {
            resetLoad()
            failures.report(Problem.UNAVAILABLE, host.playQueue.currentEntry)
            status = Status.PAUSED
            wantPlay = false
            host.publish()
        }
    }

    fun resume() {
        if (host.playQueue.currentEntry == null) return
        retryJob?.cancel()
        asked = true
        if (opening) {
            wantPlay = true
            status = Status.LOADING
            host.publish()
            return
        }
        if (activeLoad == 0L) {
            failures.resetConsecutive()
            beginOpen(currentPositionMs(), play = true, fresh = false, true, false)
            return
        }
        val expires = currentExpiresAtMs
        if (expires != null && now() >= expires) {
            beginOpen(currentPositionMs(), play = true, fresh = true, true, false)
            return
        }
        wantPlay = true
        runSound { sound.play() }
    }

    fun pause() {
        val cur = host.playQueue.currentEntry
        if (cur == null || status == Status.STOPPED || status == Status.ENDED) {
            host.publish()
            return
        }
        wantPlay = false
        asked = false
        retryJob?.cancel()
        status = Status.PAUSED
        setClock(currentPositionMs(), 0f)
        startGate.interrupt()
        // Even while opening: the track before still sounds.
        runSound { sound.pause() }
        host.publish()
        host.persistSession(includeProgress = true)
    }

    fun seek(rawPositionMs: Long) {
        if (host.playQueue.currentEntry == null) return
        // Past the end, the sound never says that it arrived there.
        val pos = rawPositionMs.coerceAtMost(durationMs ?: rawPositionMs).coerceAtLeast(0L)
        talk.soughtTo(pos)
        moveTo(pos)
    }

    fun restart() = moveTo(talk.restart())

    /** Not a place that the user waits for: when the song ends before it, the song is over. */
    private fun jumpTo(pos: Long) {
        tracker.heardTo(currentPositionMs())
        moveTo(pos)
        pendingSeekMs = null
    }

    private fun moveTo(pos: Long) {
        startGate.clear()
        tracker.onGap()
        when {
            opening -> {
                openingStartMs = pos
                setClock(pos, 0f)
                host.publish()
            }
            status == Status.ENDED ->
                beginOpen(pos, wantPlay, fresh = false, resetRetries = true, resetTracker = false)
            activeLoad == 0L -> {
                setClock(pos, 0f)
                host.publish()
            }
            else -> {
                val seekId = ++nextSeekId
                expectedSeek = seekId
                pendingSeekMs = pos
                setClock(pos, 0f)
                host.publish()
                if (!runSound { sound.seek(seekId, pos) })
                    beginOpen(pos, wantPlay, resetTracker = false)
            }
        }
        host.persistSession(includeProgress = true)
    }

    fun stop() {
        finalizeTrack(naturalEnd = false)
        val pos = currentPositionMs()
        cancelOpen()
        resetLoad()
        wantPlay = false
        startGate.clear()
        status = Status.STOPPED
        setClock(pos, 0f)
        tracker.onGap()
        runSound { sound.stop() }
        host.publish()
        host.persistSession(includeProgress = true)
    }

    fun onSoundEvent(event: SoundEvent) {
        when (event) {
            is SoundEvent.Started -> {
                if (activeLoad == 0L || event.load <= activeLoad || event.load > nextLoadId) return
                val target = pendingSeekMs
                // Seeking to the end can start the next track without a final position sample.
                if (target != null && target != durationMs) {
                    return beginOpen(target, wantPlay, resetTracker = false)
                }
                pendingSeekMs = null
                host.onStarted(event.load)
            }
            is SoundEvent.Moved -> onMoved(event)
            is SoundEvent.Length -> {
                if (event.load != activeLoad || event.durationMs <= 0L) return
                durationMs = event.durationMs
                if (clock.speed > 0f) talk.follow(currentPositionMs())
                host.publish()
                host.refreshPrep()
            }
            is SoundEvent.Stalled -> {
                if (event.load != activeLoad || !wantPlay) return
                status = Status.LOADING
                setClock(currentPositionMs(), 0f)
                tracker.onGap()
                startGate.interrupt()
                host.publish()
            }
            is SoundEvent.Ended -> {
                if (event.load != activeLoad || status == Status.ENDED) return
                // It ended before that seek reached it, and may have dropped it.
                if (event.seek < expectedSeek && pendingSeekMs != null)
                    return beginOpen(currentPositionMs(), wantPlay, resetTracker = false)
                finish()
            }
            is SoundEvent.Failed -> onFailed(event)
        }
    }

    fun endedInto() {
        runSound { sound.pause() }
        finish()
    }

    private fun finish() {
        val endPos = leaveAtEnd()
        resetLoad()
        host.onTrackEnded(endPos)
    }

    fun leaveAtEnd(): Long {
        finalizeTrack(naturalEnd = true)
        val endPos = durationMs ?: currentPositionMs()
        tracker.saveProgress(endPos, durationMs, now(), store::submitSide)
        return endPos
    }

    private fun onMoved(event: SoundEvent.Moved) {
        if (event.load != activeLoad || event.seek < expectedSeek) return
        pendingSeekMs = null
        if (event.playing) {
            if (asked == false) return
            asked = null
        }
        val nowMs = elapsed()
        if (!startGate.accept(event.positionMs, event.playing, nowMs)) return
        stoppedAtMs = null

        val prevStatus = status
        val newStatus = if (event.playing) Status.PLAYING else Status.PAUSED
        val newSpeed = if (newStatus == Status.PLAYING) 1f else 0f
        wantPlay = event.playing
        if (event.playing) {
            if (failures.failed?.id == host.playQueue.currentEntry?.id) failures.report(null)
            failures.resetConsecutive()
        }

        val drift = abs(event.positionMs - currentPositionMs())
        status = newStatus
        if (newStatus != prevStatus || newSpeed != clock.speed || drift > 300L) {
            setClock(event.positionMs, newSpeed)
        }
        if (event.playing) talk.follow(event.positionMs)
        host.publish()

        if (
            tracker.onSample(event.positionMs, event.playing, durationMs, now(), store::submitSide)
        ) {
            failures.resetRetries()
        }
        if (newStatus == Status.PLAYING) {
            if (saves.isDue()) host.persistSession(saves.withProgress(), event.positionMs)
            host.refreshPrep(explicitPosMs = event.positionMs)
        } else if (prevStatus == Status.PLAYING && newStatus == Status.PAUSED) {
            host.persistSession(includeProgress = true, explicitPosMs = event.positionMs)
        }
    }

    private fun onFailed(event: SoundEvent.Failed) {
        if (event.load != activeLoad) return host.onPreparedFailed(event.load)
        val cur = host.playQueue.currentEntry ?: return
        val pos = currentPositionMs()
        tracker.onFailure()
        resetLoad()
        if (asked == true) wantPlay = true

        when (failures.onSoundFailure(event.expired)) {
            FailureAction.REFRESH_NOW -> beginOpen(pos, wantPlay, fresh = true, false, false)
            FailureAction.RETRY_LATER -> {
                cancelOpen()
                val token = ++openToken
                status = if (wantPlay) Status.LOADING else Status.PAUSED
                setClock(pos, 0f)
                host.publish()
                retryJob = scope.launch {
                    delay(500L)
                    host.post {
                        if (token == openToken && host.playQueue.currentEntry?.id == cur.id) {
                            // Not `pos`: the user may have moved in the meantime.
                            beginOpen(currentPositionMs(), wantPlay, fresh = true, false, false)
                        }
                    }
                }
            }
            FailureAction.GIVE_UP -> handleRealFailure(event.problem, pos)
        }
    }

    private fun handleRealFailure(failProblem: Problem, posMs: Long) {
        cancelOpen()
        resetLoad()
        failures.report(failProblem, host.playQueue.currentEntry)
        if (failProblem == Problem.OFFLINE && isBack && wantPlay)
            return beginOpen(posMs, wantPlay, fresh = true, false, false)

        val nextIdx = if (wantPlay) failures.nextAfterFailure(failProblem, host.playQueue) else null
        if (nextIdx == null) {
            if (wantPlay) stoppedAtMs = stoppedAtMs ?: now()
            wantPlay = false
            status = Status.PAUSED
            setClock(posMs, 0f)
            startGate.clear()
            runSound { sound.stop() }
            host.publish()
            host.persistSession(includeProgress = true)
        } else {
            finalizeTrack(naturalEnd = false, failed = true)
            host.advanceTo(nextIdx)
        }
    }

    /** Songs came after the one that failed, or after the last one. */
    fun goOn() {
        if (stoppedAtMs == null || status != Status.PAUSED || sound.isTaken) return
        val queue = host.playQueue
        val next =
            when (val problem = failures.problemOf(queue.currentEntry)) {
                null -> queue.current
                else -> failures.nextAfterFailure(problem, queue) ?: return
            }
        stoppedAtMs = null
        if (next != queue.current) finalizeTrack(naturalEnd = false, failed = true)
        host.advanceTo(next)
    }

    /** Trying again and failing does not make the wait longer. */
    fun resumeAfterCut() {
        // What was asked before the return may still answer that there is no network.
        isBack = status == Status.LOADING
        val since = stoppedAtMs ?: return
        if (status != Status.PAUSED || failures.problem != Problem.OFFLINE || sound.isTaken) return
        if (now() - since in 0..<600_000L) resume()
    }
}
