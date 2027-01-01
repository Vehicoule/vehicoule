package org.vehicoule.engine.playback

import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.Clock
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Talk
import org.vehicoule.engine.seeds

/** Every command in random order, against what the player should do. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerRandomTest {
    private data class Op(val what: String, val a: Int = 0) {
        override fun toString() = "$what($a)"
    }

    private class Broken(message: String) : Exception(message)

    private class World(private val seed: Long) : AutoCloseable {
        private val scheduler = TestCoroutineScheduler()
        private val harness = PlaybackHarness()
        private lateinit var scope: CoroutineScope
        private lateinit var sound: LifelikeSound
        private lateinit var player: QueuePlayer
        private var opener = "ok"

        private val talk =
            listOf(Talk(0, 3_000), Talk(15_000, 18_000), Talk(37_000, 40_000)).filter {
                seed % 3 == 0L
            }

        /** Where the user may have gone to hear it. */
        private val sought = mutableSetOf<String?>()
        private var made = 0
        private var entries = listOf<String>()
        private var original: List<String>? = null
        private var current: String? = null

        /** The queue of the other universe, as it was left. */
        private data class Aside(
            val entries: List<String>,
            val original: List<String>?,
            val current: String?,
            val repeat: Repeat,
            val finished: Boolean,
            val positionMs: Long,
        )

        private var universe = Universe.MUSIC
        private var aside = Aside(listOf(), null, null, Repeat.OFF, false, 0)
        private var failed: EntryId? = null

        /** What was asked last. Null when both are right. */
        private var wants: Boolean? = false
        private var clock = Clock()
        private var clockAt = 0L
        private val badSince = HashMap<String, Long>()
        private val time
            get() = scheduler.currentTime

        private val shownMs
            get() = clock.positionMs + if (clock.speed > 0) time - clockAt else 0

        init {
            // Creating the tables takes longer than a whole sequence.
            template?.let(File(harness.dbPath)::writeBytes)
                ?: runBlocking {
                    harness.ensureSchema()
                    harness.database.close()
                    template = File(harness.dbPath).readBytes()
                }
            start()
        }

        private fun start() {
            scope = CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob())
            sound = LifelikeSound(scope, { time }, mpv = seed % 2 == 0L)
            val opens = FakeOpener { id, _ ->
                val how = opener
                delay(if (how == "slow") 3_000 else 5)
                when (how) {
                    "offline" -> Answer.Failed(Problem.OFFLINE)
                    "gone" -> Answer.Failed(Problem.NOT_FOUND)
                    "throws" -> throw IllegalStateException("opener")
                    "late" -> withTimeout(20) { awaitCancellation() }
                    else -> Answer.Ok(Playable(Media(id.value), talk = talk))
                }
            }
            player = harness.player(scope, sound, opens, now = { 1_000_000 + time })
            scope.launch {
                player.state.collect {
                    if (it.clock !== clock) clockAt = time
                    clock = it.clock
                }
            }
            runBlocking {
                val back = launch { player.restored() }
                while (!back.isCompleted) scheduler.runCurrent().also { delay(1) }
            }
            scheduler.runCurrent()
        }

        private fun check(ok: Boolean, what: String) {
            if (ok) return
            val s = player.state.value
            throw Broken(
                "$what: ${s.status} ${s.current?.item?.id?.value}@$shownMs in $entries, " +
                    "sound ${sound.current?.item}@${sound.positionMs} audible=${sound.audible}, wants=$wants",
            )
        }

        private fun go(to: String?) {
            if (to == null) return
            current = to
            wants = true
        }

        /** The other queue takes the place of this one. */
        private fun swap() {
            val state = player.state.value
            val finished = state.status == Status.ENDED
            val left = Aside(entries, original, current, state.repeat, finished, shownMs)
            entries = aside.entries
            original = aside.original
            current = aside.current
            universe = other()
            aside = left
        }

        private fun other() = if (universe == Universe.MUSIC) Universe.VIDEO else Universe.MUSIC

        /** The command reads the database, in another thread. */
        private fun settle() = runBlocking {
            val done = launch { player.flush() }
            while (!done.isCompleted) scheduler.runCurrent().also { delay(1) }
        }

        private fun playOther(items: List<Item>, at: Int) {
            player.play(items, at)
            val before = aside.repeat
            swap()
            entries = items.map { it.id.value }
            original = null
            go(entries[at])
            settle()
            check(player.state.value.repeat == before, "repeat of the other")
        }

        private fun resumeOther() {
            player.resume(other())
            if (aside.entries.isEmpty()) return settle()
            val before = aside
            swap()
            go(if (before.finished) entries[0] else current)
            settle()
            check(player.state.value.repeat == before.repeat, "came back, repeat")
            val near =
                shownMs in before.positionMs - 100..before.positionMs + 100 ||
                    (shownMs == 0L && LifelikeSound.LENGTH - before.positionMs < 3_100)
            check(before.finished || near, "came back, was at ${before.positionMs}")
        }

        /** An empty queue gives way to that one. Else what plays does not change. */
        private fun addToOther(item: Item) {
            player.addLast(listOf(item))
            if (entries.isEmpty()) {
                val finished = aside.finished
                swap()
                wants = false
                added(item, finished)
            } else {
                val id = item.id.value
                val ended = aside.finished
                aside =
                    aside.copy(
                        entries = aside.entries + id,
                        original = aside.original?.plus(id),
                        current = if (ended) id else aside.current ?: id,
                        finished = false,
                        positionMs = if (ended) 0 else aside.positionMs,
                    )
            }
            settle()
        }

        private fun added(item: Item, finished: Boolean) {
            val id = item.id.value
            entries += id
            original = original?.plus(id)
            // After the end, what is added is what plays next.
            if (finished) wants = false
            current = if (finished) id else current ?: entries[0]
        }

        fun run(op: Op) {
            val at = entries.indexOf(current)
            val chosen = player.queue.value.entries.getOrNull(op.a)
            val id = chosen?.item?.id?.value
            val first = entries.firstOrNull()?.takeIf { player.state.value.repeat == Repeat.ALL }
            val finished = player.state.value.status == Status.ENDED
            fun new(n: Int, to: Universe = universe) =
                List(n) {
                    val kind = if (to == Universe.MUSIC) Kind.TRACK else Kind.FILM
                    track("i${made++}", durationMs = LifelikeSound.LENGTH)
                        .copy(universe = to, kind = kind)
                }
            when (op.what) {
                "wait" -> return advance(op.a.toLong())
                "end" ->
                    return advance(
                        if (sound.audible) LifelikeSound.LENGTH - sound.positionMs - op.a else 0,
                    )
                "stall" -> return sound.stall()
                "fail" -> return sound.fail().also { wants = null }
                "call" -> return sound.interrupt().also { wants = null }
                "kill" -> return kill()
                "play" ->
                    new(4).let {
                        player.play(it, op.a)
                        entries = it.map { i -> i.id.value }
                        original = null
                        go(entries[op.a])
                    }
                "resume" -> player.resume().also { go(if (finished) entries[0] else current) }
                "pause" -> player.pause().also { wants = false }
                "stop" -> player.stop().also { wants = false }
                "next" -> player.next().also { if (at >= 0) go(entries.getOrNull(at + 1) ?: first) }
                "seek" ->
                    player
                        .also { sought += current }
                        .seek(op.a.toLong())
                        .also { if (finished) wants = null }
                "jump" -> chosen?.let { player.jump(it.id) }.also { go(id) }
                "other" -> playOther(new(4, other()), op.a)
                "back" -> resumeOther()
                "add other" -> addToOther(new(1, other()).single())
                "add" ->
                    new(1).let {
                        player.addLast(it)
                        added(it.single(), finished)
                    }
                "remove" ->
                    if (id != null) {
                        player.remove(chosen.id)
                        entries = entries - id
                        original = original?.minus(id)
                        if (id == current) {
                            val next =
                                entries.getOrNull(at)
                                    ?: entries.firstOrNull()?.takeIf { first != null }
                            current = next ?: entries.lastOrNull()
                            if (next == null || finished) wants = false
                        }
                    }
                "move",
                "move first" ->
                    if (id != null) {
                        val last = op.what == "move"
                        player.move(chosen.id, player.queue.value.entries[0].id.takeUnless { last })
                        val to = if (last) entries.lastIndex else if (op.a > at) at + 1 else 0
                        if (id != current)
                            entries = (entries - id).toMutableList().apply { add(to, id) }
                    }
                "shuffle" -> {
                    player.shuffle(op.a == 0)
                    if (op.a != 0) entries = original ?: entries
                    original = if (op.a == 0) original ?: entries else null
                }
                "repeat" -> player.repeat(Repeat.entries[op.a % 3])
                else -> opener = op.what
            }
            scheduler.runCurrent()
            val queue = player.queue.value
            val now = queue.entries.map { it.item.id.value }
            if (op.what == "shuffle" && op.a == 0 && now.toSet() == entries.toSet()) entries = now
            check(now == entries, "queue $now")
            check(player.playQueue.original?.map { it.item.id.value } == original, "original order")
            check(
                player.state.value.current == queue.entries.getOrNull(queue.current),
                "queue and state",
            )
            check(
                player.state.value.current?.item?.id?.value == current,
                "current should be $current",
            )
            look()
        }

        private fun advance(ms: Long) {
            val until = time + ms
            while (time < until) {
                scheduler.advanceTimeBy(minOf(100, until - time))
                scheduler.runCurrent()
                val state = player.state.value
                val id = state.current?.item?.id?.value
                check(
                    id == current || wants != false || state.status == Status.PAUSED,
                    "went on to $id",
                )
                current = id
                // A problem stays while the next one plays: only a new one changes what is right.
                val about = state.failed?.id
                val isNew = about != null && (about != failed || about == state.current?.id)
                failed = about
                if (state.status == Status.ENDED || isNew) wants = null
                look()
            }
        }

        /** Wrong for longer than a command and its event need to travel. */
        private fun lasting(what: String, bad: Boolean, ms: Long = 200) {
            if (!bad) badSince.remove(what)
            else check(time - badSince.getOrPut(what) { time } <= ms, what)
        }

        private fun look() {
            check(sound.numbersGrow, "load numbers")
            val state = player.state.value
            val playing = state.status == Status.PLAYING
            val same = sound.current?.item == state.current?.item?.id?.value
            lasting(
                "sounds while silent",
                sound.audible && !playing && state.status != Status.LOADING,
            )
            lasting(
                "plays after a pause",
                wants == false && (playing || state.status == Status.LOADING),
            )
            lasting("no sound", playing && !sound.audible, 700)
            val said = talk.any { sound.positionMs in it.fromMs..<it.toMs }
            lasting(
                "talk is heard",
                universe == Universe.MUSIC && same && sound.audible && said && current !in sought,
            )
            lasting("another entry sounds", playing && !same)
            lasting(
                "position",
                playing && same && sound.audible && abs(shownMs - sound.positionMs) > 400,
                600,
            )
        }

        private fun kill() {
            val before = player.playQueue
            val at = shownMs
            val finished = player.state.value.status == Status.ENDED
            val store =
                QueuePlayer::class.java.getDeclaredField("store").apply { isAccessible = true }
            runBlocking { (store.get(player) as SessionStore).flush() }
            stop()
            badSince.clear()
            start()
            wants = false
            val near =
                shownMs in at - 5_700..at + 700 ||
                    (shownMs == 0L && LifelikeSound.LENGTH - at < 3_700)
            check(finished || near, "came back, was at $at")
            check(
                player.playQueue.entries.map { it.id } == before.entries.map { it.id },
                "came back, queue",
            )
            check(
                player.playQueue.original?.map { it.id } == before.original?.map { it.id } ||
                    entries.isEmpty(),
                "came back, order",
            )
            check(player.playQueue.current == before.current, "came back, current")
        }

        /** Everything works again: nothing is stuck, and a new play sounds. */
        fun finish() {
            opener = "ok"
            advance(6_000)
            repeat(5) { if (stuck()) advance(100) }
            check(!stuck(), "stuck")
            run(Op("play", 1))
            advance(1_000)
            check(player.state.value.status == Status.PLAYING && sound.audible, "dead")
        }

        private fun stuck(): Boolean {
            val status = player.state.value.status
            return status == Status.LOADING || (wants == true && status != Status.PLAYING)
        }

        private fun stop() {
            scope.cancel()
            while (!scope.coroutineContext.job.isCompleted) scheduler.runCurrent().also {
                Thread.yield()
            }
        }

        override fun close() = stop().also { runBlocking { harness.close() } }
    }

    private fun sequence(seed: Long): List<Op> {
        val random = Random(seed)
        val all =
            ("play,resume,pause,stop,next,seek,jump,add,remove,move,move first,shuffle,repeat,other," +
                    "back,add other,ok,slow,offline,gone,throws,late,stall,fail,call,kill")
                .split(',')
        // A few kinds at a time reach deeper than all of them together.
        val some = List(random.nextInt(3, 9)) { all.random(random) }
        return listOf(Op("play", random.nextInt(4))) +
            List(random.nextInt(4, 20)) {
                when (random.nextInt(6)) {
                    0,
                    1 -> Op("wait", listOf(1, 20, 100, 600, 4_900, 9_000).random(random))
                    2 -> Op("end", listOf(0, 1, 2, 300).random(random))
                    else ->
                        some.random(random).let {
                            Op(
                                it,
                                if (it == "seek") listOf(0, 15_000, 90_000).random(random)
                                else random.nextInt(4),
                            )
                        }
                }
            }
    }

    private fun broken(seed: Long, ops: List<Op>): String? =
        try {
            World(seed).use { world -> ops.forEach(world::run).also { world.finish() } }
            null
        } catch (e: Broken) {
            e.message
        }

    @Test
    fun `random commands never break the player`() {
        for (seed in seeds(400)) {
            var ops = sequence(seed)
            if (broken(seed, ops) == null) continue
            var at = 0
            while (at < ops.size) {
                val less = ops.filterIndexed { i, _ -> i != at }
                if (broken(seed, less) != null) ops = less.also { at = 0 } else at++
            }
            fail("seed $seed, $ops: ${broken(seed, ops)}")
        }
    }

    @Test
    fun `a pause right after playList is kept`() = runBlocking {
        val harness = PlaybackHarness()
        val list = listOf(Triple(EntryId("e"), track("a"), 0L))
        harness.insertUserList(ItemId("list"), "list", list)
        val scope = CoroutineScope(SupervisorJob())
        val player = harness.player(scope)
        player.restored()
        player.playList(ItemId("list"))
        player.pause()
        withTimeout(5_000) { while (player.queue.value.entries.isEmpty()) delay(5) }
        delay(100)
        assertNotEquals(Status.PLAYING, player.state.value.status)
        scope.cancel()
        scope.coroutineContext.job.join()
        harness.close()
    }

    private companion object {
        var template: ByteArray? = null
    }
}
