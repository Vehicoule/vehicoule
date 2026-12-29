package org.vehicoule.engine.playback

import kotlin.math.abs
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Clock
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

internal interface TransportHost {
    val playQueue: PlayQueue

    fun post(block: () -> Unit)

    fun publish()

    fun persistSession(includeProgress: Boolean, explicitPosMs: Long? = null)

    fun clearPrep(notifySound: Boolean)

    fun clearPrepCooldown(entryId: EntryId)

    fun refreshPrep(explicitPosMs: Long? = null)

    fun advanceTo(index: Int)

    fun onTrackEnded(endPos: Long)

    fun onStarted(load: Long)
}

/**
 * Owns opening, loading, seeking, clock interpolation, sound-event fencing, start-gate filtering,
 * and play/progress tracking for the active entry.
 */
internal class Transport(
    private val opener: Opener,
    private val sound: Sound,
    private val store: SessionStore,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val host: TransportHost,
) {
    var status: Status = Status.STOPPED
    var durationMs: Long? = null
    var problem: Problem? = null

    private var clockAnchorPosMs = 0L
    private var clockAnchorNowMs = now()
    private var clockSpeed = 0f
    var clockValue: Clock = Clock()
        private set

    private var nextLoadId = 0L
    var activeLoad = 0L
        private set

    private var hasPlayedCurrentLoad = false
    var currentMedia: Media? = null
        private set

    var currentExpiresAtMs: Long? = null
        private set

    private var nextSeekId = 0L
    private var expectedSeek = 0L
    var wantPlay = false
        private set

    private var opening = false
    private var openingStartMs = 0L
    private var openToken = 0L
    private var openJob: Job? = null
    private var retryJob: Job? = null
    private var lastPosSaveNowMs = clockAnchorNowMs
    private var lastProgressSaveNowMs = clockAnchorNowMs

    private val failures = FailurePolicy()
    val startGate = StartGate()
    val tracker = PlayTracker()

    fun nextLoadId(): Long = ++nextLoadId

    fun resetFailures() = failures.resetConsecutive()

    fun markSavedNow() {
        lastPosSaveNowMs = now()
    }

    fun currentPositionMs(): Long =
        if (clockSpeed == 0f) clockAnchorPosMs
        else (clockAnchorPosMs + (now() - clockAnchorNowMs)).coerceAtLeast(0L)

    fun remainingMs(explicitPosMs: Long? = null): Long? {
        val dur = durationMs ?: return null
        return (dur - (explicitPosMs ?: currentPositionMs())).coerceAtLeast(0L)
    }

    fun setClock(positionMs: Long, speed: Float) {
        val pos = positionMs.coerceAtLeast(0L)
        clockAnchorPosMs = pos
        clockAnchorNowMs = now()
        clockSpeed = speed
        clockValue = Clock(pos, TimeSource.Monotonic.markNow(), speed)
    }

    fun finalizeTrack(naturalEnd: Boolean) {
        tracker.onLeave(naturalEnd, durationMs, store::submitSide)
        if (!naturalEnd && !startGate.active) {
            tracker.saveProgress(currentPositionMs(), durationMs, now(), store::submitSide)
        }
    }

    fun cancelOpen(clearPrep: Boolean) {
        openJob?.cancel()
        openJob = null
        retryJob?.cancel()
        retryJob = null
        openToken++
        opening = false
        host.clearPrep(clearPrep)
    }

    private fun resetLoad() {
        activeLoad = 0L
        hasPlayedCurrentLoad = false
        currentMedia = null
        currentExpiresAtMs = null
    }

    fun clearActivePlayback(newStatus: Status, posMs: Long = 0L, stopSound: Boolean = false) {
        val item = host.playQueue.currentEntry?.item
        cancelOpen(clearPrep = false)
        resetLoad()
        wantPlay = false
        startGate.clear()
        status = newStatus
        durationMs = item?.durationMs
        setClock(posMs, 0f)
        tracker.reset(item)
        if (stopSound) runSound { sound.stop() }
    }

    fun acceptStarted(load: Long, item: Item, playable: Playable?) {
        activeLoad = load
        hasPlayedCurrentLoad = true
        currentMedia = playable?.media
        currentExpiresAtMs = playable?.expiresAtMs
        expectedSeek = 0L
        wantPlay = true
        opening = false
        startGate.clear()
        failures.resetRetries()
        failures.resetConsecutive()
        problem = null
        status = Status.PLAYING
        durationMs = item.durationMs
        setClock(0L, 1f)
        tracker.reset(item)
        tracker.onStarted(now())
    }

    fun beginOpen(
        startMs: Long = 0L,
        play: Boolean = true,
        fresh: Boolean = false,
        resetRetries: Boolean = true,
        resetTracker: Boolean = true,
    ) {
        val cur = host.playQueue.currentEntry ?: return
        cancelOpen(clearPrep = false)
        resetLoad()
        expectedSeek = 0L
        wantPlay = play
        opening = true
        openingStartMs = startMs.coerceAtLeast(0L)
        if (resetRetries) failures.resetRetries()
        if (resetTracker) tracker.reset(cur.item) else tracker.onGap()
        startGate.clear()
        durationMs = cur.item.durationMs
        status = if (play) Status.LOADING else Status.PAUSED
        setClock(openingStartMs, 0f)
        host.publish()

        val token = ++openToken
        val entryId = cur.id
        host.clearPrepCooldown(entryId)
        openJob = scope.launch {
            val answer =
                try {
                    opener.open(cur.item, fresh)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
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

    fun loadMedia(playable: Playable, startMs: Long, play: Boolean) {
        val load = nextLoadId()
        activeLoad = load
        hasPlayedCurrentLoad = false
        currentMedia = playable.media
        currentExpiresAtMs = playable.expiresAtMs
        expectedSeek = 0L
        wantPlay = play
        opening = false
        if (startMs > 0L) startGate.arm(startMs) else startGate.clear()
        status = if (play) Status.LOADING else Status.PAUSED
        setClock(startMs, 0f)
        host.publish()
        if (!trySound { sound.load(load, playable.media, startMs, play) }) {
            resetLoad()
            problem = Problem.UNAVAILABLE
            status = Status.PAUSED
            wantPlay = false
            host.publish()
        }
    }

    fun resume() {
        if (host.playQueue.currentEntry == null) return
        retryJob?.cancel()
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
        retryJob?.cancel()
        status = Status.PAUSED
        setClock(currentPositionMs(), 0f)
        tracker.onGap()
        if (activeLoad > 0L) runSound { sound.pause() }
        host.publish()
        host.persistSession(includeProgress = true)
    }

    fun seek(rawPositionMs: Long) {
        if (host.playQueue.currentEntry == null) return
        val pos = rawPositionMs.coerceAtLeast(0L)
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
                setClock(pos, if (status == Status.PLAYING) 1f else 0f)
                host.publish()
                runSound { sound.seek(seekId, pos) }
            }
        }
        host.persistSession(includeProgress = true)
    }

    fun stop() {
        finalizeTrack(naturalEnd = false)
        val pos = currentPositionMs()
        cancelOpen(clearPrep = false)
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
            is SoundEvent.Started -> host.onStarted(event.load)
            is SoundEvent.Moved -> onMoved(event)
            is SoundEvent.Length -> {
                if (event.load != activeLoad || event.durationMs <= 0L) return
                durationMs = event.durationMs
                host.publish()
                host.refreshPrep()
            }
            is SoundEvent.Stalled -> {
                if (event.load != activeLoad || !wantPlay) return
                status = Status.LOADING
                setClock(currentPositionMs(), 0f)
                tracker.onGap()
                host.publish()
            }
            is SoundEvent.Ended -> {
                if (
                    event.load != activeLoad || event.seek < expectedSeek || status == Status.ENDED
                ) {
                    return
                }
                finalizeTrack(naturalEnd = true)
                val endPos = durationMs ?: currentPositionMs()
                tracker.saveProgress(endPos, durationMs, now(), store::submitSide)
                host.onTrackEnded(endPos)
            }
            is SoundEvent.Failed -> onFailed(event)
        }
    }

    private fun onMoved(event: SoundEvent.Moved) {
        if (event.load != activeLoad || event.seek < expectedSeek) return
        val nowMs = now()
        if (!startGate.accept(event.positionMs, event.playing, nowMs)) return

        val prevStatus = status
        val newStatus =
            when {
                event.playing -> Status.PLAYING
                !hasPlayedCurrentLoad && wantPlay -> Status.LOADING
                else -> Status.PAUSED
            }
        val newSpeed = if (newStatus == Status.PLAYING) 1f else 0f
        if (event.playing) {
            hasPlayedCurrentLoad = true
            wantPlay = true
            problem = null
            failures.resetConsecutive()
        } else if (newStatus == Status.PAUSED) {
            wantPlay = false
        }

        val drift = abs(event.positionMs - currentPositionMs())
        status = newStatus
        if (newStatus != prevStatus || newSpeed != clockSpeed || drift > 300L) {
            setClock(event.positionMs, newSpeed)
        }
        host.publish()

        if (newStatus == Status.PLAYING) {
            if (prevStatus != Status.PLAYING) {
                lastPosSaveNowMs = nowMs
                lastProgressSaveNowMs = nowMs
            }
            if (tracker.onPlayingSample(event.positionMs, durationMs, nowMs, store::submitSide)) {
                failures.resetRetries()
            }
            if (nowMs - lastPosSaveNowMs >= 1_000L) {
                // The library reads its marks again after each change of progress: less often.
                val withProgress = nowMs - lastProgressSaveNowMs >= 5_000L
                if (withProgress) lastProgressSaveNowMs = nowMs
                host.persistSession(withProgress, explicitPosMs = event.positionMs)
            }
            host.refreshPrep(explicitPosMs = event.positionMs)
        } else if (prevStatus == Status.PLAYING && newStatus == Status.PAUSED) {
            tracker.onGap()
            host.persistSession(includeProgress = true, explicitPosMs = event.positionMs)
        }
    }

    private fun onFailed(event: SoundEvent.Failed) {
        if (event.load != activeLoad) return
        val cur = host.playQueue.currentEntry ?: return
        val pos = currentPositionMs()
        tracker.onFailure()
        resetLoad()

        when (failures.onSoundFailure(event.expired)) {
            FailureAction.REFRESH_NOW -> beginOpen(pos, wantPlay, fresh = true, false, false)
            FailureAction.RETRY_LATER -> {
                cancelOpen(clearPrep = false)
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
        cancelOpen(clearPrep = false)
        resetLoad()
        opening = false
        problem = failProblem

        val nextIdx = if (wantPlay) failures.nextAfterFailure(failProblem, host.playQueue) else null
        if (nextIdx == null) {
            wantPlay = false
            status = Status.PAUSED
            setClock(posMs, 0f)
            host.publish()
        } else {
            finalizeTrack(naturalEnd = false)
            host.advanceTo(nextIdx)
            beginOpen(0L, play = true, fresh = false, resetRetries = true, resetTracker = true)
        }
    }

    fun runSound(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private inline fun trySound(block: () -> Unit): Boolean =
        try {
            block()
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
}
