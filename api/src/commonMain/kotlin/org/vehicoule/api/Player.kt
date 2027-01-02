package org.vehicoule.api

import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.StateFlow

/** One owner of sound. Commands return at once; [state] says what happened. */
interface Player {
    val state: StateFlow<PlayerState>
    val queue: StateFlow<Queue>

    /**
     * Replaces the queue of their universe; that of another one is kept aside. Without a start, the
     * first one plays, or any of them when [shuffled].
     */
    fun play(items: List<Item>, startAt: Int? = null, shuffled: Boolean = false)

    /**
     * The whole of an album, a playlist or a person, also what no screen has loaded yet. Starts as
     * soon as it can. Given up if the user goes on meanwhile with what was paused before.
     */
    fun playAll(inside: Item, startAt: ItemId? = null, shuffled: Boolean = false)

    fun playList(list: ItemId, startAt: EntryId? = null, shuffled: Boolean = false)

    /** Plays the item, then what a plugin finds goes well after it. */
    fun playRadio(item: Item)

    fun resume()

    /**
     * Goes on with what was played. Played alone, what comes after it among these [items] follows;
     * an album, a playlist or a person brings all it holds.
     */
    fun resume(items: List<Item>)

    /** Goes on with the queue of [universe], kept aside when another one played. */
    fun resume(universe: Universe)

    fun pause()

    fun next()

    /** Back to the start after three seconds, else the one before. */
    fun previous()

    fun seek(positionMs: Long)

    /** Ends playback and keeps the queue. */
    fun stop()

    fun jump(entry: EntryId)

    /** An album or a playlist among [items] brings all it holds. */
    fun addNext(items: List<Item>)

    fun addLast(items: List<Item>)

    fun remove(entry: EntryId)

    /** Null puts it last. What plays does not move, and what comes after it stays after it. */
    fun move(entry: EntryId, before: EntryId?)

    fun shuffle(on: Boolean)

    fun repeat(mode: Repeat)

    /** Null cancels it. */
    fun sleep(timer: Sleep?)
}

data class PlayerState(
    val current: Entry? = null,
    val status: Status = Status.STOPPED,
    val clock: Clock = Clock(),
    val durationMs: Long? = null,
    val shuffled: Boolean = false,
    val repeat: Repeat = Repeat.OFF,
    val sleep: Sleep? = null,
    val problem: Problem? = null,
    /** What [problem] is about. Another one may be playing already. */
    val failed: Entry? = null,
)

enum class Status {
    STOPPED,
    LOADING,
    PLAYING,
    PAUSED,
    ENDED,
}

enum class Repeat {
    OFF,
    ALL,
    ONE,
}

/** Changes on play, pause and seek only. The UI computes the position on each frame. */
data class Clock(
    val positionMs: Long = 0,
    val since: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    /** 0 when nothing moves. */
    val speed: Float = 0f,
) {
    fun now(): Long =
        if (speed == 0f) positionMs
        else positionMs + (since.elapsedNow().inWholeMilliseconds * speed).toLong()
}

data class Queue(val entries: List<Entry> = emptyList(), val current: Int = -1)

sealed interface Sleep {
    data class After(
        val duration: Duration,
        val since: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    ) : Sleep {
        fun left(): Duration = (duration - since.elapsedNow()).coerceAtLeast(Duration.ZERO)
    }

    data object EndOfItem : Sleep
}
