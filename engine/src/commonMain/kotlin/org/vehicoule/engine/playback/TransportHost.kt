package org.vehicoule.engine.playback

import org.vehicoule.api.EntryId
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

internal interface TransportHost {
    val playQueue: PlayQueue

    fun post(block: () -> Unit)

    fun publish()

    fun persistSession(includeProgress: Boolean, explicitPosMs: Long? = null)

    fun clearPrep()

    fun onPreparedFailed(load: Long)

    fun clearPrepCooldown(entryId: EntryId)

    fun refreshPrep(explicitPosMs: Long? = null)

    fun advanceTo(index: Int)

    fun onTrackEnded(endPos: Long)

    fun onStarted(load: Long)
}

internal fun TransportHost.stateOf(transport: Transport, sleep: Sleep?) =
    PlayerState(
        current = playQueue.currentEntry,
        status = transport.status,
        clock = transport.clockValue,
        durationMs = transport.durationMs,
        shuffled = playQueue.shuffled,
        repeat = playQueue.repeat,
        sleep = sleep,
        problem = transport.failures.problem,
        failed = transport.failures.failed,
    )

internal fun TransportHost.sessionOf(
    transport: Transport,
    universe: Universe,
    queueVersion: Long,
    positionMs: Long,
) =
    SessionSnapshot(
        universe = universe,
        present = true,
        queueVersion = queueVersion,
        queue = playQueue,
        positionMs = positionMs,
        ended = transport.status == Status.ENDED,
        durationMs = transport.durationMs,
        listen = transport.tracker.snapshot(),
    )
