package org.vehicoule.engine.playback

import kotlin.time.TimeSource
import kotlinx.coroutines.Deferred
import org.vehicoule.api.Clock
import org.vehicoule.api.Item
import org.vehicoule.api.Kind

/** Where the sound is, between two things it says. */
internal class PlayClock(private val elapsed: () -> Long) {
    private var anchorMs = 0L
    private var anchorAtMs = elapsed()
    var speed = 0f
        private set

    var value = Clock()
        private set

    fun nowMs(): Long =
        if (speed == 0f) anchorMs else (anchorMs + (elapsed() - anchorAtMs)).coerceAtLeast(0L)

    fun set(positionMs: Long, speed: Float) {
        anchorMs = positionMs.coerceAtLeast(0L)
        anchorAtMs = elapsed()
        this.speed = speed
        value = Clock(anchorMs, TimeSource.Monotonic.markNow(), speed)
    }
}

/** How often the place is written while it plays. */
internal class SavePace(private val elapsed: () -> Long) {
    private var savedAtMs = elapsed()
    private var progressAtMs = savedAtMs

    fun isDue() = elapsed() - savedAtMs >= 1_000L

    /** The library reads its marks again after each change of progress: less often. */
    fun withProgress() =
        (elapsed() - progressAtMs >= 5_000L).also {
            if (it) progressAtMs = elapsed()
        }

    fun done() {
        savedAtMs = elapsed()
    }
}

/**
 * Hides spurious low positions (like 0 ms) emitted while resuming a track at [targetMs] until the
 * player reports within 1.5 s of [targetMs] or has been playing for 500 ms.
 */
internal class StartGate {
    private var targetMs: Long = 0L
    private var playingSinceNowMs: Long? = null

    val active: Boolean
        get() = targetMs > 0L

    fun arm(startMs: Long) {
        targetMs = startMs.coerceAtLeast(0L)
        playingSinceNowMs = null
    }

    fun clear() {
        targetMs = 0L
        playingSinceNowMs = null
    }

    /** Only playing without a break tells where the sound really is. */
    fun interrupt() {
        playingSinceNowMs = null
    }

    /** Returns true if the position sample should be accepted, false if it must stay hidden. */
    fun accept(positionMs: Long, playing: Boolean, nowMs: Long): Boolean {
        if (targetMs <= 0L) return true
        if (positionMs >= targetMs - 1_500L) {
            clear()
            return true
        }
        if (playing) {
            val since = playingSinceNowMs ?: nowMs.also { playingSinceNowMs = it }
            if (nowMs - since >= 500L) {
                clear()
                return true
            }
        } else {
            interrupt()
        }
        return false
    }
}

internal data class Listen(
    val startedAtMs: Long,
    val generation: Deferred<Long>,
    val heardMs: Long,
    val recordedMs: Long?,
)

/**
 * Tracks heard time for play counting (30 s heard or natural end of a shorter track), continuous
 * good-sound time for expiry-retry resets, and item progress / 95 % completion for long-form media.
 */
internal class PlayTracker(private val store: SessionStore) {
    private var item: Item? = null
    private var listen: Listen? = null
    private var goodSoundMs: Long = 0L
    private var lastHeardPosMs: Long? = null
    private var sounded = false
    private var progressFinished: Boolean = false

    fun snapshot() = listen

    fun reset(newItem: Item?, saved: Listen? = null) {
        item = newItem
        listen = saved
        goodSoundMs = 0L
        lastHeardPosMs = null
        sounded = false
        progressFinished = false
    }

    fun onGap() {
        lastHeardPosMs = null
    }

    /** What was heard since the last sample, before a jump. */
    fun heardTo(positionMs: Long) {
        val sinceMs = positionMs - (lastHeardPosMs ?: return)
        if (sinceMs in 1L..2_500L) listen = listen?.let { it.copy(heardMs = it.heardMs + sinceMs) }
    }

    fun onFailure() {
        lastHeardPosMs = null
        goodSoundMs = 0L
    }

    /** It follows without a gap: what comes before the first position was heard too. */
    fun onStarted() {
        lastHeardPosMs = 0L
    }

    /**
     * A paused sample closes the last audible interval. Returns true once 30 s of good sound has
     * accumulated since start or last failure so expiry/retry counters reset.
     */
    fun onSample(
        positionMs: Long,
        playing: Boolean,
        durationMs: Long?,
        nowMs: Long,
        emit: (SideWrite) -> Unit,
    ): Boolean {
        val current = item ?: return false
        val prev = lastHeardPosMs
        if (!playing && (prev == null || listen == null)) return false
        sounded = true
        var play = listen ?: Listen(nowMs, store.historyAtStart(current.universe), 0L, null)
        var resetRetries = false
        if (prev != null) {
            val delta = positionMs - prev
            if (delta in 1L..2_500L) {
                play = play.copy(heardMs = play.heardMs + delta)
                goodSoundMs += delta
                if (goodSoundMs >= 30_000L) {
                    goodSoundMs = 0L
                    resetRetries = true
                }
            }
        }
        lastHeardPosMs = if (playing) positionMs else null
        if (play.recordedMs == null && play.heardMs >= 30_000L) {
            play = play.copy(recordedMs = play.heardMs)
            emit(SideWrite.Play(current, play, play.heardMs))
        }
        listen = play
        checkFinished(current, positionMs, durationMs, nowMs, emit)
        return resetRetries
    }

    fun onLeave(naturalEnd: Boolean, durationMs: Long?, emit: (SideWrite) -> Unit) {
        val current = item ?: return
        val play = listen ?: return
        var heardMs = play.heardMs
        val dur = durationMs ?: current.durationMs
        val last = lastHeardPosMs
        if (naturalEnd && dur != null && last != null && dur - last in 1L..2_500L)
            heardMs += dur - last
        val shortComplete = naturalEnd && dur != null && dur in 1L..<30_000L
        if (play.recordedMs != null || heardMs >= 30_000L || shortComplete) {
            val played = if (heardMs > 0L) heardMs else (dur ?: 0L)
            if (played > 0L && played != play.recordedMs) {
                listen = play.copy(heardMs = heardMs, recordedMs = played)
                emit(SideWrite.Play(current, play, played))
            }
        }
    }

    fun saveProgress(
        positionMs: Long,
        durationMs: Long?,
        nowMs: Long,
        emit: (SideWrite) -> Unit,
    ) {
        val current = item ?: return
        // Not before it was heard: opening a film must not put its place back to 0.
        if (!sounded || !current.tracksProgress() || progressFinished) return
        val fraction = fraction(current, positionMs, durationMs) ?: return
        checkFinished(current, positionMs, durationMs, nowMs, emit)
        if (!progressFinished) {
            emit(SideWrite.Progress(current, positionMs, fraction, nowMs))
        }
    }

    private fun checkFinished(
        current: Item,
        positionMs: Long,
        durationMs: Long?,
        nowMs: Long,
        emit: (SideWrite) -> Unit,
    ) {
        if (!current.tracksProgress() || progressFinished) return
        if ((fraction(current, positionMs, durationMs) ?: return) >= 0.95) {
            progressFinished = true
            emit(SideWrite.Finished(current, nowMs))
        }
    }

    private fun fraction(current: Item, positionMs: Long, durationMs: Long?): Double? =
        (durationMs ?: current.durationMs)
            ?.takeIf { it > 0L }
            ?.let { (positionMs.toDouble() / it).coerceIn(0.0, 1.0) }

    private fun Item.tracksProgress(): Boolean =
        kind == Kind.FILM || kind == Kind.EPISODE || kind == Kind.CHAPTER || kind == Kind.BOOK
}
