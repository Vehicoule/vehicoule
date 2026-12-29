package org.vehicoule.engine.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Next
import org.vehicoule.api.Problem

/** What goes well after an item, from a plugin. */
internal fun interface Radio {
    suspend fun after(item: ItemId, next: Next?): Answer<ItemList>
}

/**
 * Refills the tail of the queue from [Radio] while fewer than 5 entries remain after the current
 * one, stopping on failure, empty answers, or a new queue replacement.
 */
internal class RadioFeed(
    private val radio: Radio,
    private val scope: CoroutineScope,
    private val onResult: (token: Long, answer: Answer<ItemList>) -> Unit,
) {
    private var token = 0L
    private var active = false
    private var seed: ItemId? = null
    private var next: Next? = null
    private var inFlight = false
    private var job: Job? = null

    fun start(seedItem: ItemId, remaining: Int) {
        cancel()
        active = true
        seed = seedItem
        next = null
        inFlight = false
        maybeRefill(remaining)
    }

    fun cancel() {
        job?.cancel()
        job = null
        token++
        active = false
        seed = null
        next = null
        inFlight = false
    }

    fun maybeRefill(remaining: Int) {
        if (!active || inFlight || remaining >= 5) return
        val currentSeed = seed ?: return
        val callToken = token
        val cursor = next
        inFlight = true
        job = scope.launch {
            val answer =
                try {
                    radio.after(currentSeed, cursor)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Answer.Failed(Problem.PLUGIN_FAILED)
                }
            onResult(callToken, answer)
        }
    }

    /** Returns newly deduplicated items to append, or null when nothing should be added. */
    fun onDone(callToken: Long, answer: Answer<ItemList>, queue: PlayQueue): List<Item>? {
        if (callToken != token || !active) return null
        inFlight = false
        return when (answer) {
            is Answer.Failed -> {
                active = false
                null
            }
            is Answer.Ok -> {
                val list = answer.value
                if (list.items.isEmpty()) {
                    active = false
                    null
                } else {
                    val seen = queue.entries.mapTo(HashSet()) { it.item.id }
                    val fresh = list.items.filter { seen.add(it.id) }
                    next = list.next
                    // Nothing new counts as empty, or a radio that repeats itself is asked forever.
                    if (list.next == null || fresh.isEmpty()) active = false
                    fresh
                }
            }
        }
    }
}
