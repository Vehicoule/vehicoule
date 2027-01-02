package org.vehicoule.engine.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.vehicoule.api.Entry
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.online.playable

/** What an album, a playlist or a person holds, page after page. Answers what stopped it. */
internal fun interface Inside {
    suspend fun read(group: Item, onPage: suspend (List<Item>) -> Unit): Problem?
}

private suspend fun Inside.readSafely(
    group: Item,
    onPage: suspend (List<Item>) -> Unit,
): Problem? {
    var isEmpty = true
    val problem =
        try {
            read(group) {
                isEmpty = false
                onPage(it)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Problem.PLUGIN_FAILED
        }
    return problem ?: Problem.NOT_FOUND.takeIf { isEmpty }
}

/** Reads a group for `playAll`, beside the player. Its commands are called in the player's turn. */
internal class WholeGroup(
    private val inside: Inside,
    private val scope: CoroutineScope,
    private val inTurn: (suspend () -> Unit) -> Unit,
    private val play:
        suspend (items: List<Item>, startAt: Int?, shuffled: Boolean, sounds: Boolean) -> Unit,
    private val append: (List<Item>) -> Unit,
    /** Without anything to play, [Problem] is the only answer to the user. */
    private val onProblem: (Problem, nothing: Boolean) -> Unit,
) {
    private var token = 0L
    private var job: Job? = null

    /** A pause before the first page is for what was asked last. */
    var sounds = true

    /**
     * What it will replace was paused already when it was asked for, and the user saw it. Not so
     * while the last session is on its way back.
     */
    private var isOverPaused = false

    /** Whose queue it will replace. Null once it did. */
    var opens: Universe? = null
        private set

    /** From `playAll` until all of it is in the queue. */
    var plays = false
        private set

    private val held = mutableListOf<suspend () -> Unit>()

    /** What the user adds meanwhile is for the queue that comes, else for the one that stays. */
    fun hold(add: suspend () -> Unit) {
        held += add
    }

    private suspend fun opened() {
        opens = null
        val adds = held.toList()
        held.clear()
        adds.forEach { attempt(it) }
    }

    suspend fun cancel() {
        token++
        job?.cancel()
        job = null
        plays = false
        opened()
    }

    /**
     * The user wants sound. The last gesture wins: what was paused before goes on, and the group is
     * given up. After a pause made since, it is the group that is wanted.
     */
    suspend fun goOn(isPaused: Boolean) {
        if (!sounds) isOverPaused = false
        if (opens != null && isOverPaused && isPaused) cancel()
        sounds = true
    }

    suspend fun start(group: Item, startAt: ItemId?, shuffled: Boolean, isPaused: Boolean) {
        cancel()
        sounds = true
        isOverPaused = isPaused
        opens = group.universe
        plays = true
        val turn = turns()
        job = scope.launch {
            val waiting = ArrayList<Item>()
            var begun = false
            suspend fun begin() {
                begun = true
                val at = waiting.indexOfFirst { it.id == startAt }.takeIf { it >= 0 }
                turn {
                    attempt { play(waiting, at, shuffled, sounds) }
                    opened()
                }
            }
            val problem =
                inside.readSafely(group) { page ->
                    if (begun) return@readSafely turn { append(page) }
                    waiting += page
                    if (!shuffled && (startAt == null || page.any { it.id == startAt })) begin()
                }
            if (!begun && waiting.isNotEmpty()) begin()
            turn {
                plays = false
                if (problem != null) {
                    onProblem(problem, waiting.isEmpty())
                    opened()
                }
            }
        }
    }

    /** What is asked for in a turn of its own, unless something else was played since. */
    private fun turns(): (suspend () -> Unit) -> Unit {
        val mine = token
        return { block -> inTurn { if (mine == token) block() } }
    }

    /**
     * What comes after the song [after] among [items] is added to it, and all of them when it is
     * not there, once that is sure. What plays needs none of it: the page it was asked from says
     * what is missing.
     */
    suspend fun follow(items: List<Item>, after: ItemId) {
        cancel()
        val turn = turns()
        job = scope.launch {
            val before = ArrayList<Item>()
            var found = false
            var isWhole = true
            fun add(page: List<Item>) {
                val at = if (found) -1 else page.indexOfFirst { it.id == after }
                if (at >= 0) found = true
                val next = page.drop(at + 1)
                if (!found) before += page else if (next.isNotEmpty()) turn { append(next) }
            }
            val songs = items.takeWhile { it.kind in playable }
            add(songs)
            for (item in items.drop(songs.size)) {
                if (item.kind in playable) add(listOf(item))
                else if (inside.readSafely(item) { add(it) } != null) isWhole = false
            }
            if (!found && isWhole && before.isNotEmpty()) turn { append(before) }
        }
    }
}

/**
 * What the user adds. A group is read beside the player, and keeps its place in the queue
 * meanwhile. Its functions are called in the player's turn.
 */
internal class Additions(
    private val inside: Inside,
    private val scope: CoroutineScope,
    private val inTurn: (suspend () -> Unit) -> Unit,
    private val queueOf: suspend (Universe) -> PlayQueue,
    private val insert: suspend (Universe, List<Entry>, Place) -> Unit,
    private val onProblem: (Problem) -> Unit,
) {
    private class Pending(val universe: Universe, val place: Place) {
        var job: Job? = null
    }

    /** In the order of the queue: of two at the same place, the first goes before. */
    private val pending = mutableListOf<Pending>()

    suspend fun add(items: List<Item>, next: Boolean) {
        // The queue of one universe may be out of reach: the others still get theirs.
        for ((universe, part) in items.groupBy { it.universe }) attempt {
            add(universe, part, next)
        }
    }

    private suspend fun add(universe: Universe, part: List<Item>, next: Boolean) {
        val mine = Pending(universe, queueOf(universe).place(next))
        pending.add(if (next) 0 else pending.size, mine)
        val known = part.takeWhile { it.kind in playable }
        if (known.isNotEmpty()) attempt { put(mine, known) }
        if (known.size == part.size) pending -= mine
        else mine.job = scope.launch { read(mine, part.drop(known.size)) }
    }

    /** That queue is replaced. */
    fun forget(universe: Universe) {
        for (old in pending.filter { it.universe == universe }) old.job?.cancel()
        pending.removeAll { it.universe == universe }
    }

    private suspend fun read(mine: Pending, items: List<Item>) {
        fun turn(block: suspend () -> Unit) = inTurn { if (mine in pending) block() }
        var problem: Problem? = null
        for (item in items) {
            if (item.kind in playable) turn { put(mine, listOf(item)) }
            else problem = inside.readSafely(item) { page -> turn { put(mine, page) } } ?: problem
        }
        turn {
            pending -= mine
            problem?.let(onProblem)
        }
    }

    private suspend fun put(mine: Pending, items: List<Item>) {
        val added = items.map(::newEntry)
        insert(mine.universe, added, mine.place)
        // What follows goes after them, and so does all that waits behind.
        for (it in pending.drop(pending.indexOf(mine))) {
            if (it.universe == mine.universe) it.place.after(added, own = it === mine)
        }
    }
}
