@file:OptIn(ExperimentalCoroutinesApi::class)

package org.vehicoule.engine.playback

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.vehicoule.api.*
import org.vehicoule.engine.*

/** Random sequences mixing groups, radio, universes, restarts, and database trouble. */
class PlayerGroupsRandomTest {
    @Test
    fun `random groups, universes and database trouble keep the rules`() {
        for (seed in seeds(40)) {
            val r = Random(seed)
            var ops =
                List(r.nextInt(15, 40)) {
                    Op(KINDS.random(r), r.nextInt(8), r.nextInt(4), r.nextInt(8))
                }
            if (broken(seed, ops) == null) continue
            var at = 0
            while (at < ops.size) {
                val less = ops.filterIndexed { i, _ -> i != at }
                if (broken(seed, less) != null) ops = less.also { at = 0 } else at++
            }
            fail("seed $seed, $ops: ${broken(seed, ops)}")
        }
    }

    private fun broken(seed: Long, ops: List<Op>): String? =
        try {
            World(seed).use { it.run(ops) }
            null
        } catch (e: Broken) {
            e.message
        }
}

/** One command and what it is about. The numbers are read as each command needs. */
private data class Op(val k: String, val a: Int = 0, val b: Int = 0, val c: Int = 0)

private class Broken(message: String) : Exception(message)

private val SONGS = listOf(Kind.TRACK, Kind.EPISODE, Kind.CHAPTER)
private val GROUPS = listOf(Kind.ALBUM, Kind.SERIES, Kind.PLAYLIST)
private val PROBLEMS = listOf(null, null, Problem.OFFLINE, Problem.PLUGIN_FAILED)
private val KINDS =
    ("play play playAll playAll radio page page page gend gend rrep add add add " +
            "pause resume stop resU resU next prev jump move remove shuffle repeat " +
            "end fail cold restart full unread dbok")
        .split(' ')

private class World(private val seed: Long) : AutoCloseable {
    private val scheduler = TestCoroutineScheduler()
    private val harness = PlaybackHarness()
    private lateinit var scope: CoroutineScope
    private lateinit var sound: FakeSound
    private lateinit var player: QueuePlayer
    private val groups = mutableListOf<Group>()
    private val radios = ArrayDeque<Pair<ItemId, CompletableDeferred<Answer<ItemList>>>>()
    private val held = mutableListOf<Triple<Universe, List<ItemId>, Group?>>()
    private val expected = Universe.entries.associateWith { Expected() }.toMutableMap()
    private var seq = 0
    private var load = 0L
    private var audible = false
    private var sounded = false
    private var silent = true
    private var full = false
    private var unreadable = false
    private var unread = false
    private var playAll: Group? = null
    private var playAllSounds = false

    private fun start(waitRestored: Boolean) {
        scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob())
        load = 0L
        audible = false
        sounded = false
        sound = FakeSound(autoStart = true).apply { onCall = ::onSound }
        groups.clear()
        radios.clear()
        held.clear()
        playAll = null
        playAllSounds = false
        val opener = FakeOpener { id, _ -> Answer.Ok(Playable(Media(id.value))) }
        val radio = Radio { id, _ ->
            CompletableDeferred<Answer<ItemList>>().also { radios.addLast(id to it) }.await()
        }
        val inside = Inside { g, onPage ->
            val open = groups.find { it.id == g.id.value } ?: return@Inside Problem.NOT_FOUND
            for (p in open.ch) onPage(p)
            open.problem
        }
        val now = { 1_000_000L + scheduler.currentTime }
        player = harness.player(scope, sound, opener, radio, inside, now, Random(seed))
        if (waitRestored) awaitDone { player.restored() } else scheduler.runCurrent()
        silent = true
        unread = unreadable
    }

    private fun onSound(c: SoundCall) {
        when (c) {
            is SoundCall.Load -> load = c.load.also { audible = c.play }
            SoundCall.Play -> if (load > 0L) audible = true
            SoundCall.Pause -> audible = false
            SoundCall.Stop -> load = 0L.also { audible = false }
            else -> Unit
        }
        if (c is SoundCall.Play || (c is SoundCall.Load && c.play)) sounded = true
    }

    private fun awaitDone(block: suspend () -> Unit) = runBlocking {
        val j = launch { block() }
        while (!j.isCompleted) scheduler.runCurrent().also { if (!j.isCompleted) delay(1) }
        scheduler.runCurrent()
    }

    private fun settle() =
        repeat(2) {
            val d = CompletableDeferred<Unit>()
            player.post { d.complete(Unit) }
            awaitDone { d.await() }
        }

    private fun stopScope() =
        scope.cancel().also { awaitDone { scope.coroutineContext.job.join() } }

    private fun reset(wait: Boolean) {
        awaitDone { player.flush() }
        stopScope()
        start(wait)
    }

    private fun u(i: Int) = Universe.entries[i.mod(3)]

    private fun shown() = player.queue.value.entries.firstOrNull()?.item?.universe

    private fun song(u: Universe) = mediaItem("${u.name[0]}${seq++}", SONGS[u.ordinal], 40_000L)

    private fun album(u: Universe, id: String) = Item(ItemId(id), u, GROUPS[u.ordinal], id)

    private fun newGroup(u: Universe, whole: Boolean, at: Boolean = false, sh: Boolean = false) =
        Group("${if (whole) "whole" else "ag"}${seq++}", u, whole).also {
            if (at) it.at = ItemId("t_${it.id}")
            it.sh = sh
            groups += it
        }

    private fun check(ok: Boolean, msg: String) {
        if (ok) return
        val q = player.queue.value
        val es = q.entries.map { it.item.id.value }
        throw Broken("$msg | ${player.state.value.status} ${q.current}/${es.size} $es")
    }

    private fun expect(u: Universe, ids: List<ItemId>, g: Group? = null, dir: Boolean = false) {
        if (!dir && playAll?.u == u && playAll?.opened == false) {
            held += Triple(u, ids, g)
            return
        }
        val cu = shown()
        if (unread && (cu == null || u == cu) || unreadable && (cu == null || u != cu)) return
        val st = expected.getValue(u)
        st.added += ids
        if (g != null) st.pending.add(g).also { st.albums[g.id] = mutableListOf() }
    }

    private fun addSong(u: Universe) = song(u).also { expect(u, listOf(it.id)) }

    private fun settled(replaced: Boolean, dropHeld: Boolean = false) {
        val g = playAll ?: return
        playAll = null
        val list = held.toList().also { held.clear() }
        if (replaced) expected[g.u] = Expected()
        if (!dropHeld) for ((hu, ids, hg) in list) expect(hu, ids, hg, dir = true)
    }

    private fun replaces(target: Universe) {
        settled(false, dropHeld = playAll?.u == target)
        expected[target] = Expected()
        silent = false
        unread = false
    }

    fun run(ops: List<Op>) = runBlocking {
        start(true)
        runFrom(ops, 0, 0)
        finish()
    }

    private suspend fun runFrom(ops: List<Op>, start: Int, depth: Int): Int {
        var i = start
        while (i < ops.size) {
            val op = ops[i]
            when {
                op.k == "full" && !full -> {
                    full = true
                    val s = if (op.b % 2 == 0) "" else "DELETE FROM queue_entry"
                    val n = if (op.a % 2 == 0) 1 else Int.MAX_VALUE
                    harness.database.whileFull(s, n) { i = runFrom(ops, i + 1, depth + 1) }
                    full = false
                }
                op.k == "unread" && !unreadable -> {
                    unreadable = true
                    harness.database.whileUnreadable { i = runFrom(ops, i + 1, depth + 1) }
                    unreadable = false
                }
                op.k == "dbok" && depth > 0 -> return i + 1
                op.k == "full" || op.k == "unread" || op.k == "dbok" -> i++
                else -> step(op).also { i++ }
            }
        }
        return i
    }

    private fun step(op: Op) {
        sounded = false
        val q0 = player.queue.value
        val es = q0.entries
        val u0 = shown()
        val rep = player.state.value.repeat
        when (op.k) {
            "play" -> {
                val xs = MutableList(op.b % 3 + 1) { song(u(op.a)) }
                if (op.c and 1 != 0) xs += song(u(op.a + 1))
                val at = if (op.c and 2 != 0) op.b % xs.size else null
                replaces(xs[at ?: 0].universe)
                player.play(xs, at, op.c and 4 != 0)
            }
            "playAll" -> {
                settled(false)
                val g = newGroup(u(op.a), true, op.b % 2 == 1, op.c % 2 == 1)
                playAll = g
                playAllSounds = true
                player.playAll(album(g.u, g.id), g.at, g.sh)
            }
            "radio" -> replaces(u(op.a)).also { player.playRadio(song(u(op.a))) }
            "page",
            "gend" -> {
                val open = groups.filter { !it.closed }
                val g = open.getOrNull(op.a % open.size.coerceAtLeast(1)) ?: return
                val ok =
                    if (op.k == "page") {
                        val p = MutableList(op.b % 2 + 1) { song(g.u) }
                        if (++g.pages == 2 && g.at != null) p[0] = p[0].copy(id = g.at!!)
                        g.items += p.size
                        g.ch.trySend(p)
                        val st = expected.getValue(g.u)
                        val hit = g.at == null || p.any { it.id == g.at }
                        val opens = g === playAll && !g.opened && !g.sh && hit
                        val okDb = !unread && (!unreadable || g.u == shown())
                        if (!opens && !g.whole && g in st.pending && okDb) {
                            st.added += p.map { it.id }
                            st.albums[g.id]?.addAll(p.map { it.id })
                        }
                        if (opens) true else null
                    } else {
                        g.closed = true
                        g.problem = PROBLEMS[op.b % 4]
                        g.ch.close()
                        if (!g.whole) expected.getValue(g.u).pending -= g
                        if (g === playAll && !g.opened) g.items > 0 else null
                    }
                if (ok != null) {
                    g.opened = ok
                    if (ok) unread = false
                    if (ok && playAllSounds) silent = false
                    settled(ok)
                }
            }
            "rrep" -> {
                val (id, d) = radios.removeFirstOrNull() ?: return
                val ru = Universe.entries.first { it.name[0] == id.value[0] }
                val ans =
                    when (op.a % 4) {
                        0 -> Answer.Ok(ItemList(listOf(song(ru), song(ru)), Next("n${seq++}")))
                        1 -> Answer.Ok(ItemList(listOf(song(ru))))
                        2 -> Answer.Ok(ItemList(emptyList()))
                        else -> Answer.Failed(Problem.OFFLINE)
                    }
                d.complete(ans)
            }
            "add" -> {
                val tu = u(op.a)
                val xs =
                    when (op.b) {
                        0 -> listOf(addSong(tu))
                        1,
                        3 -> {
                            val song = if (op.b == 3) listOf(addSong(tu)) else emptyList()
                            val g = newGroup(tu, false).also { expect(tu, emptyList(), it) }
                            song + album(tu, g.id)
                        }
                        else -> listOf(addSong(tu), addSong(u(op.a + 1)))
                    }
                if (op.c % 2 == 0) player.addNext(xs) else player.addLast(xs)
            }
            "pause",
            "stop" -> {
                if (op.k == "pause") player.pause() else player.stop()
                silent = true
                playAllSounds = false
            }
            "resume" -> {
                player.resume()
                playAllSounds = true
                if (es.isNotEmpty()) silent = false
            }
            "resU" -> {
                val tu = u(op.a)
                playAllSounds = true
                player.resume(tu)
                settle()
                if (tu != u0) isBack(tu)
                if (tu != u0 && shown() == tu && player.queue.value.entries.isNotEmpty()) {
                    settled(false)
                    unread = false
                    silent = false
                } else if (tu == u0 && es.isNotEmpty()) silent = false
                return checkInvariants(op)
            }
            "next" -> {
                if (es.isNotEmpty() && (q0.current + 1 < es.size || rep == Repeat.ALL))
                    silent = false
                player.next()
            }
            "prev" -> {
                val ok = player.state.value.clock.positionMs <= 3_000L
                if (es.isNotEmpty() && ok && (q0.current > 0 || rep == Repeat.ALL)) silent = false
                player.previous()
            }
            "jump" ->
                es.getOrNull(op.a % 5)?.let { player.jump(it.id).also { silent = false } } ?: return
            "move" -> {
                val e = es.getOrNull(op.a % 5) ?: return
                val before = if (op.b == 0) null else es.getOrNull(op.c % 5)?.id
                if (before == e.id) return
                player.move(e.id, before)
                if (u0 != null) expected.getValue(u0).moved = true
            }
            "remove" -> {
                val e = es.getOrNull(op.a % 5) ?: return
                player.remove(e.id)
                if (u0 != null) {
                    expected.getValue(u0).added -= e.item.id
                    expected.getValue(u0).albums.values.forEach { it -= e.item.id }
                }
                if (es.size == 1) {
                    settled(false)
                    silent = true
                    u0?.let { expected.getValue(it).kept = PlayQueue() }
                }
            }
            "shuffle" -> player.shuffle(op.a % 2 == 0)
            "repeat" -> player.repeat(Repeat.entries[op.a % 3])
            "end" -> {
                if (!audible || load == 0L) return
                audible = false.also { sound.emit(SoundEvent.Ended(load, 0L)) }
            }
            "fail" -> {
                if (load == 0L) return
                audible = false
                sound.emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, op.a % 2 == 0))
                settle().also { scheduler.advanceTimeBy(600L) }
            }
            "restart" -> {
                val exact = !full && !unreadable && !unread
                val before = player.playQueue
                reset(true)
                if (full) Universe.entries.forEach { expected[it] = Expected() }
                else if (exact) eq("restart", before, player.playQueue)
                return checkInvariants(op)
            }
            "cold" -> return if (!unreadable && !full && !unread) coldRestart(op) else Unit
        }
        settle()
        if (es.isEmpty() && shown() != null && shown() != Universe.MUSIC && unread) unread = false
        checkInvariants(op)
    }

    private fun coldRestart(op: Op) {
        awaitDone { player.flush() }
        stopScope()
        val locked = CountDownLatch(1)
        val hold = CountDownLatch(1)
        val t = thread {
            runBlocking { harness.database.read { locked.countDown().also { hold.await() } } }
        }
        locked.await()
        start(false)
        val tu = u(op.a)
        val g = newGroup(tu, true)
        val fresh = song(tu)
        val mode = op.b
        silent = false
        if (mode == 0) player.pause()
        else if (mode != 2) player.addLast(listOf(song(tu))) else player.resume(u(op.a + 1))
        if (mode == 3) player.play(listOf(fresh)) else player.playAll(album(tu, g.id))
        g.ch.trySend(listOf(fresh)).also { g.ch.close() }
        g.closed = true
        expected[tu] = Expected()
        hold.countDown()
        t.join()
        awaitDone { player.restored() }
        settle()
        val ids = player.queue.value.entries.map { it.item.id }
        when (mode) {
            0 ->
                check(player.state.value.status == Status.PLAYING && audible, "cold pause->playAll")
            1,
            3 -> check(ids == listOf(fresh.id), "cold addLast->play")
            else -> check(shown() == tu && ids == listOf(fresh.id), "cold resume->playAll")
        }
        checkInvariants(op)
    }

    private fun eq(tag: String, a: PlayQueue, b: PlayQueue) {
        val ao = (a.original ?: a.entries).map { it.id }
        val bo = (b.original ?: b.entries).map { it.id }
        val ok = b.entries.map { it.id } == a.entries.map { it.id } && bo == ao
        val au = a.entries.firstOrNull()?.item?.universe
        val bu = b.entries.firstOrNull()?.item?.universe
        check(ok && b.current == a.current && b.repeat == a.repeat && bu == au, "$tag")
    }

    private fun checkInvariants(op: Op) {
        val q = player.queue.value
        val s = player.state.value
        val pq = player.playQueue
        val es = q.entries
        val u = shown()
        if (u != null) {
            val okO = pq.original.orEmpty().all { it.item.universe == u }
            check(es.all { it.item.universe == u } && okO && q.current in es.indices, "u/cur $op")
        } else check(q.current == -1 && s.status == Status.STOPPED, "empty $op")
        check(s.current == es.getOrNull(q.current), "cur $op")
        check(es.map { it.id }.distinct().size == es.size, "dup $op")
        if (silent) {
            val idle = s.status != Status.PLAYING && s.status != Status.LOADING
            check(idle && !audible && !sounded, "silent $op")
        }
        if (unread || u == null) return
        val st = expected.getValue(u)
        st.kept = if (s.status == Status.ENDED) pq.copy(current = 0) else pq
        val present = es.map { it.item.id }.toSet()
        check(st.added.all { it in present }, "added lost from $u after $op")
        if (!st.moved) {
            val ord = (pq.original ?: pq.entries).map { it.item.id }
            for ((g, a) in st.albums) if (a.size >= 2)
                check(ord.filter { it in a.toSet() } == a, "album $g")
        }
    }

    /** The queue of [u] comes back, with what was added to it meanwhile. */
    private fun isBack(u: Universe) {
        val kept = expected.getValue(u).kept
        if (kept.entries.isEmpty() || unreadable || unread) return
        val now = player.playQueue
        val ids = now.entries.map { it.id }
        check(shown() == u && ids.containsAll(kept.entries.map { it.id }), "$u is not back")
        if (ids.size == kept.entries.size)
            check(now.currentEntry?.id == kept.currentEntry?.id, "$u is back elsewhere")
    }

    private fun finish() {
        if (unread) return
        val snap = HashMap<Universe, PlayQueue>()
        // Twice: what waited for an album goes to its queue when another universe comes.
        for (u in Universe.entries + Universe.entries) {
            silent = false
            val other = shown() != u
            player.resume(u)
            settle()
            if (other) isBack(u)
            if (shown() == u && player.queue.value.entries.isNotEmpty()) {
                checkInvariants(Op("resU", u.ordinal))
                snap[u] = player.playQueue
            } else check(expected.getValue(u).added.isEmpty(), "$u lost added")
        }
        val last = player.playQueue
        reset(true)
        eq("finish-last", last, player.playQueue)
        for ((u, q0) in snap) {
            player.resume(u)
            settle()
            eq("finish-$u", q0, player.playQueue)
        }
    }

    override fun close() = stopScope().also { runBlocking { harness.close() } }
}
