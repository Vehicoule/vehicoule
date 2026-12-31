package org.vehicoule.engine.playback

import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Problem

internal enum class FailureAction {
    REFRESH_NOW,
    RETRY_LATER,
    GIVE_UP,
}

/** Tracks per-entry retries and consecutive failures across entries (Rules 20–24). */
internal class FailurePolicy {
    var problem: Problem? = null
        private set

    /** What [problem] is about. */
    var failed: Entry? = null
        private set

    /**
     * It stays while another entry plays instead, so that the screen can say which one could not.
     * It goes once that one is heard, or once the player leaves an entry for any other reason.
     */
    fun report(problem: Problem?, about: Entry? = null) {
        this.problem = problem
        failed = about
    }

    fun problemOf(entry: Entry?): Problem? = problem.takeIf {
        failed != null && failed?.id == entry?.id
    }

    private var expiryRefreshCount = 0
    private var otherRetryCount = 0
    private val failedEntryIds = mutableSetOf<EntryId>()

    fun resetRetries() {
        expiryRefreshCount = 0
        otherRetryCount = 0
    }

    fun resetConsecutive() {
        failedEntryIds.clear()
    }

    fun canRefreshExpired(): Boolean {
        if (expiryRefreshCount >= 2) return false
        expiryRefreshCount++
        return true
    }

    fun onSoundFailure(expired: Boolean): FailureAction =
        if (expired) {
            if (canRefreshExpired()) FailureAction.REFRESH_NOW else FailureAction.GIVE_UP
        } else if (otherRetryCount < 1) {
            otherRetryCount++
            FailureAction.RETRY_LATER
        } else {
            FailureAction.GIVE_UP
        }

    /**
     * Records a real failure and returns the next entry index to auto-advance to, or `null` when
     * auto-advance must stop (Rule 24).
     */
    fun nextAfterFailure(problem: Problem, queue: PlayQueue): Int? {
        if (problem == Problem.OFFLINE || problem == Problem.TOO_MANY_REQUESTS) return null
        val cur = queue.currentEntry
        if (cur != null) failedEntryIds += cur.id
        // As if the user pressed next: repeating a track that cannot play leads nowhere.
        if (failedEntryIds.size >= 5) return null
        var index = queue.current
        repeat(queue.entries.size) {
            index = queue.copy(current = index).nextIndex(manual = true) ?: return null
            if (queue.entries[index].id !in failedEntryIds) return index
        }
        return null
    }
}

/** False when the sound refused. */
internal fun runSound(block: () -> Unit): Boolean =
    try {
        block()
        true
    } catch (_: Exception) {
        false
    }
