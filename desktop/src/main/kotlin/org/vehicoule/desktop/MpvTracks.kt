package org.vehicoule.desktop

import org.vehicoule.engine.SoundEvent

internal const val POLL_INTERVAL_NS = 500_000_000L

/** The budget of "next track": a longer silence is told. */
private const val SILENCE_NS = 250_000_000L

internal class TrackEntry(val load: Long, val seq: Long, val stream: StreamEntry?)

internal class PendingSeek(val seek: Long, val positionMs: Long)

/** [ended], whose follower is still being opened. */
internal class Takeover(val ended: SoundEvent.Ended, val endMs: Long?) {
    val stallNs = System.nanoTime() + SILENCE_NS
}
