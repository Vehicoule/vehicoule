package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.uuid.Uuid
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Universe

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

    /** After the current one. */
    val remaining: Int
        get() = if (current >= 0) entries.lastIndex - current else 0

    fun toApiQueue(): Queue = Queue(entries, current)

    /** Holds [before] in the same orders, and maybe more at the end. */
    fun continues(before: PlayQueue): Boolean {
        fun List<Entry>.startsWith(old: List<Entry>) =
            this === old || (size >= old.size && old.indices.all { this[it].id == old[it].id })
        return entries.startsWith(before.entries) &&
            (original ?: entries).startsWith(before.original ?: before.entries)
    }

    fun replace(items: List<Item>, startAt: Int?, shuffled: Boolean, random: Random): PlayQueue {
        if (items.isEmpty()) return this
        val universe = items.universe(startAt)
        val before = items.take(startAt?.coerceIn(0, items.lastIndex) ?: 0)
        val created = items.filter { it.universe == universe }.map(::newEntry)
        val first =
            if (startAt == null && shuffled) random.nextInt(created.size)
            else before.count { it.universe == universe }
        return PlayQueue(created, first, repeat = repeat).shuffle(shuffled, random)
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

    /** After the current one, or at the end. */
    fun place(next: Boolean): Place {
        fun List<Entry>.before(): MutableSet<EntryId> {
            val last = if (next) indexOfFirst { it.id == currentEntry?.id } else lastIndex
            return take(last + 1).mapTo(HashSet()) { it.id }
        }
        return Place(entries.before(), (original ?: entries).before())
    }

    /** Once the queue has [ended], what is added is what plays next. */
    fun add(added: List<Entry>, place: Place, ended: Boolean): PlayQueue {
        if (added.isEmpty()) return this
        if (entries.isEmpty())
            return copy(entries = added, current = 0, original = added.takeIf { shuffled })
        fun List<Entry>.with(shuffled: Boolean, atLeast: Int): List<Entry> {
            val at = maxOf(place.indexIn(this, shuffled), atLeast)
            return take(at) + added + drop(at)
        }
        // Behind the one that plays, it would not be heard.
        val shown = entries.with(shuffled, atLeast = current + 1)
        return copy(
            entries = shown,
            current = if (ended) shown.indexOf(added.first()) else current,
            original = original?.with(shuffled = false, atLeast = 0),
        )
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

    /**
     * The queue may have gone on since the user took [entry]: what plays stays there, and what was
     * to come still is. Otherwise some of it would count as played without being heard.
     */
    fun move(entry: EntryId, before: EntryId?): PlayQueue {
        val from = entries.indexOfFirst { it.id == entry }
        if (from < 0 || from == current || before == entry) return this
        val asked = if (before == null) entries.size else entries.indexOfFirst { it.id == before }
        if (asked < 0) return this
        val to = if (from > current) maxOf(asked, current + 1) else asked
        val moved = entries.toMutableList()
        moved.add(if (from < to) to - 1 else to, moved.removeAt(from))
        return copy(
            entries = moved,
            current = if (from < current && to > current) current - 1 else current,
        )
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

/**
 * Where something goes: after all of these, in the order [shown] and in the one without shuffle.
 * Still right once the user changed the queue.
 */
internal class Place(
    private val shown: MutableSet<EntryId>,
    private val unshuffled: MutableSet<EntryId>,
) {
    /** What was put there: the rest follows it, wherever the user moves it. */
    private val own = HashSet<EntryId>()

    /** They were put before it, or there when they are its [own]. */
    fun after(added: List<Entry>, own: Boolean) {
        added.mapTo(if (own) this.own else shown) { it.id }
        if (!own) added.mapTo(unshuffled) { it.id }
    }

    fun indexIn(entries: List<Entry>, isShuffled: Boolean): Int {
        val last = entries.indexOfLast { it.id in own }
        val before = if (isShuffled) shown else unshuffled
        return (if (last >= 0) last else entries.indexOfLast { it.id in before }) + 1
    }
}

/** A queue holds one universe: that of the item it starts with. */
internal fun List<Item>.universe(startAt: Int?): Universe =
    get((startAt ?: 0).coerceIn(0, lastIndex)).universe

internal fun newEntry(item: Item) = Entry(EntryId(Uuid.random().toString()), item)
