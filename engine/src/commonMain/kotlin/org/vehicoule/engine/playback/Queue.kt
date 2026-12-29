package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.uuid.Uuid
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep

/**
 * Pure queue state and rules. [original] is non-null while shuffled and holds the unshuffled order;
 * edits while shuffled keep both orders in sync except [move], which only reorders [entries].
 */
internal data class PlayQueue(
    val entries: List<Entry> = emptyList(),
    val current: Int = -1,
    val original: List<Entry>? = null,
    val repeat: Repeat = Repeat.OFF,
) {
    val currentEntry: Entry?
        get() = entries.getOrNull(current)

    val shuffled: Boolean
        get() = original != null

    fun toApiQueue(): Queue = Queue(entries, current)

    fun replace(items: List<Item>, startAt: Int, shuffled: Boolean, random: Random): PlayQueue {
        if (items.isEmpty()) return this
        val created = items.map { Entry(newEntryId(), it) }
        val clamped = startAt.coerceIn(0, created.lastIndex)
        return if (shuffled) {
            val anchor = created[clamped]
            val rest = created.filterIndexed { i, _ -> i != clamped }.shuffled(random)
            PlayQueue(listOf(anchor) + rest, current = 0, original = created, repeat = repeat)
        } else {
            PlayQueue(created, current = clamped, original = null, repeat = repeat)
        }
    }

    fun shuffle(on: Boolean, random: Random): PlayQueue {
        if (on == shuffled) return this
        if (entries.isEmpty()) {
            return copy(original = if (on) emptyList() else null)
        }
        return if (on) {
            val anchor = entries[current]
            val rest = entries.filterIndexed { i, _ -> i != current }.shuffled(random)
            copy(entries = listOf(anchor) + rest, current = 0, original = entries)
        } else {
            val orig = original ?: return this
            val anchor = entries[current]
            val idx = orig.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0)
            copy(entries = orig, current = idx, original = null)
        }
    }

    fun addNext(items: List<Item>): PlayQueue {
        if (items.isEmpty()) return this
        val created = items.map { Entry(newEntryId(), it) }
        if (entries.isEmpty()) {
            return copy(entries = created, current = 0, original = if (shuffled) created else null)
        }
        val anchorId = entries[current].id
        val newEntries = entries.toMutableList().apply { addAll(current + 1, created) }
        val newOriginal = original?.let { orig ->
            val pos = orig.indexOfFirst { it.id == anchorId }
            orig.toMutableList().apply { addAll(if (pos >= 0) pos + 1 else size, created) }
        }
        return copy(entries = newEntries, original = newOriginal)
    }

    fun addLast(items: List<Item>): PlayQueue {
        if (items.isEmpty()) return this
        val created = items.map { Entry(newEntryId(), it) }
        if (entries.isEmpty()) {
            return copy(entries = created, current = 0, original = if (shuffled) created else null)
        }
        return copy(entries = entries + created, original = original?.plus(created))
    }

    fun remove(entry: EntryId): RemoveOutcome {
        val idx = entries.indexOfFirst { it.id == entry }
        if (idx < 0) return RemoveOutcome.Unchanged
        val kept = entries.filterNot { it.id == entry }
        val keptOriginal = original?.filterNot { it.id == entry }
        if (kept.isEmpty()) {
            return RemoveOutcome.Emptied(
                copy(entries = emptyList(), current = -1, original = keptOriginal),
            )
        }
        if (idx != current) {
            val newCurrent = if (idx < current) current - 1 else current
            return RemoveOutcome.KeptCurrent(
                copy(entries = kept, current = newCurrent, original = keptOriginal),
            )
        }
        // Current entry was removed.
        return if (idx < kept.size) {
            RemoveOutcome.CurrentChanged(
                copy(entries = kept, current = idx, original = keptOriginal),
                pauseAtZero = false,
            )
        } else if (repeat == Repeat.ALL) {
            RemoveOutcome.CurrentChanged(
                copy(entries = kept, current = 0, original = keptOriginal),
                pauseAtZero = false,
            )
        } else {
            RemoveOutcome.CurrentChanged(
                copy(entries = kept, current = kept.lastIndex, original = keptOriginal),
                pauseAtZero = true,
            )
        }
    }

    fun move(entry: EntryId, before: EntryId?): PlayQueue {
        val from = entries.indexOfFirst { it.id == entry }
        if (from < 0) return this
        if (before != null) {
            if (before == entry) return this
            if (entries.none { it.id == before }) return this
        }
        val anchorId = currentEntry?.id
        val moved = entries.toMutableList()
        val item = moved.removeAt(from)
        if (before == null) {
            moved.add(item)
        } else {
            val to = moved.indexOfFirst { it.id == before }
            moved.add(to, item)
        }
        val newCurrent = anchorId?.let { id -> moved.indexOfFirst { it.id == id } } ?: -1
        return copy(entries = moved, current = newCurrent)
    }

    fun jumpIndex(entry: EntryId): Int = entries.indexOfFirst { it.id == entry }

    fun nextIndex(manual: Boolean): Int? {
        if (entries.isEmpty() || current < 0) return null
        if (!manual && repeat == Repeat.ONE) return current
        if (current + 1 < entries.size) return current + 1
        return if (repeat == Repeat.ALL) 0 else null
    }

    fun prepareIndex(sleep: Sleep?): Int? =
        if (sleep == Sleep.EndOfItem) null else nextIndex(manual = false)

    /** Null means restart the current entry at 0; non-null is the index to move to. */
    fun previousIndex(positionMs: Long): Int? {
        if (entries.isEmpty() || current < 0) return null
        if (positionMs > 3_000L) return null
        if (current > 0) return current - 1
        return if (repeat == Repeat.ALL) entries.lastIndex else null
    }
}

internal sealed interface RemoveOutcome {
    data object Unchanged : RemoveOutcome

    data class Emptied(val queue: PlayQueue) : RemoveOutcome

    data class KeptCurrent(val queue: PlayQueue) : RemoveOutcome

    data class CurrentChanged(val queue: PlayQueue, val pauseAtZero: Boolean) : RemoveOutcome
}

private fun newEntryId(): EntryId = EntryId(Uuid.random().toString())
