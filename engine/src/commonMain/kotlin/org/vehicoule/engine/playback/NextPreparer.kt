package org.vehicoule.engine.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Problem
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Sound

internal class Ready(val load: Long, val playable: Playable)

/**
 * Prepares the next entry in advance for gapless playback, deferring expiring addresses until the
 * last 60 s (unless they outlive the current track) and backing off for 10 s after any failure.
 */
internal class NextPreparer(
    private val opener: Opener,
    private val sound: Sound,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val elapsed: () -> Long,
    private val nextLoadId: () -> Long,
    private val onResult: (token: Long, entryId: EntryId, answer: Answer<Playable>) -> Unit,
) {
    private var token = 0L
    private var job: Job? = null
    private var inFlightEntryId: EntryId? = null
    private var preparedLoad = 0L
    private var preparedEntryId: EntryId? = null
    private var preparedPlayable: Playable? = null
    private var deferredEntryId: EntryId? = null
    private var deferredExpiresAtMs = 0L
    private val cooldownUntil = mutableMapOf<EntryId, Long>()

    fun clearCooldown(entryId: EntryId) {
        cooldownUntil.remove(entryId)
    }

    fun clearAllCooldowns() {
        cooldownUntil.clear()
    }

    fun onFailed(load: Long) {
        if (load != preparedLoad) return
        preparedEntryId?.let { cooldownUntil[it] = elapsed() + 10_000L }
        clear()
    }

    fun clear() {
        job?.cancel()
        job = null
        inFlightEntryId = null
        deferredEntryId = null
        token++
        val hadPrepared = preparedLoad != 0L
        preparedLoad = 0L
        preparedEntryId = null
        preparedPlayable = null
        if (hadPrepared) runSound { sound.prepare(nextLoadId(), null) }
    }

    /** What is known of it already, to play it now. Its load is 0 when the sound has none. */
    fun take(entryId: EntryId): Ready? {
        val playable = preparedPlayable?.takeIf { preparedEntryId == entryId } ?: return null
        if (playable.expiresAtMs.let { it != null && it <= now() }) return null
        val ready = Ready(preparedLoad, playable)
        preparedLoad = 0L
        clear()
        return ready
    }

    fun takeStarted(load: Long): Pair<EntryId, Playable?>? {
        if (load == 0L || load != preparedLoad) return null
        val entryId = preparedEntryId ?: return null
        val playable = preparedPlayable
        preparedLoad = 0L
        preparedEntryId = null
        preparedPlayable = null
        deferredEntryId = null
        return entryId to playable
    }

    fun refresh(target: Entry?, remainingMs: Long?, playing: Boolean) {
        if (target == null) {
            clear()
            return
        }
        if (preparedEntryId != null && preparedEntryId != target.id) {
            clear()
        }
        if (inFlightEntryId != null && inFlightEntryId != target.id) {
            job?.cancel()
            job = null
            inFlightEntryId = null
            token++
        }
        if (!playing) return
        val nowMs = now()
        if (preparedEntryId == target.id) {
            val exp = preparedPlayable?.expiresAtMs
            if (exp != null && exp <= nowMs) {
                clear()
                cooldownUntil[target.id] = elapsed() + 10_000L
            }
            return
        }
        if (inFlightEntryId == target.id) return
        val cooldown = cooldownUntil[target.id]
        if (cooldown != null && elapsed() < cooldown) return

        var fresh = false
        if (deferredEntryId == target.id) {
            val inLast60s = remainingMs != null && remainingMs <= 60_000L
            val outlives = remainingMs != null && deferredExpiresAtMs >= nowMs + remainingMs
            if (!inLast60s && !outlives) return
            fresh = deferredExpiresAtMs <= nowMs + remainingMs
            deferredEntryId = null
        }

        val callToken = ++token
        inFlightEntryId = target.id
        job = scope.launch {
            val answer =
                try {
                    opener.open(target.item, fresh)
                } catch (_: Exception) {
                    ensureActive()
                    Answer.Failed(Problem.PLUGIN_FAILED)
                }
            onResult(callToken, target.id, answer)
        }
    }

    fun onDone(
        callToken: Long,
        entryId: EntryId,
        answer: Answer<Playable>,
        currentTarget: Entry?,
        remainingMs: Long?,
    ) {
        if (callToken != token || inFlightEntryId != entryId) return
        inFlightEntryId = null
        if (currentTarget?.id != entryId) return

        val nowMs = now()
        when (answer) {
            is Answer.Failed -> cooldownUntil[entryId] = elapsed() + 10_000L
            is Answer.Ok -> {
                val playable = answer.value
                val expires = playable.expiresAtMs
                if (expires != null && expires <= nowMs) {
                    cooldownUntil[entryId] = elapsed() + 10_000L
                    deferredEntryId = entryId
                    deferredExpiresAtMs = expires
                    return
                }
                if (expires != null) {
                    val ready =
                        remainingMs != null &&
                            (remainingMs <= 60_000L || expires >= nowMs + remainingMs)
                    if (!ready) {
                        deferredEntryId = entryId
                        deferredExpiresAtMs = expires
                        return
                    }
                }
                preparedEntryId = entryId
                preparedPlayable = playable
                // Taking over by itself, it would start with what is not the song.
                if (playable.startsWithTalk) return
                val prepLoad = nextLoadId()
                preparedLoad = prepLoad
                runSound { sound.prepare(prepLoad, playable.media) }
            }
        }
    }
}
