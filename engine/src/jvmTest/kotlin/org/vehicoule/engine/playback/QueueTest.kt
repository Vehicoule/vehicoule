package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.EntryId
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class QueueTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `play replaces the queue, clamps startAt, and ignores empty items`() = runTest {
        val sound = FakeSound(autoStart = true)
        val player = harness.run { player(sound = sound) }
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))

        player.play(emptyList())
        runCurrent()
        assertEquals(emptyList(), player.queue.value.entries)
        assertEquals(-1, player.queue.value.current)
        assertEquals(Status.STOPPED, player.state.value.status)

        player.play(listOf(a, b, c), startAt = 99)
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == c.id }
        assertEquals(2, player.queue.value.current)

        player.play(listOf(a, b), startAt = -5)
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }
        assertEquals(listOf(a.id, b.id), player.queue.value.entries.map { it.item.id })
        assertEquals(0, player.queue.value.current)

        val loadsBefore = sound.loads.size
        player.play(emptyList())
        runCurrent()
        assertEquals(listOf(a.id, b.id), player.queue.value.entries.map { it.item.id })
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(loadsBefore, sound.loads.size)
    }

    @Test
    fun `every place gets a new EntryId even when the same track appears twice`() = runTest {
        val player = harness.run { player() }
        val a = track("a")
        val b = track("b")

        player.play(listOf(a, b, a))
        val q1 = player.queue.first { it.entries.size == 3 }
        val ids1 = q1.entries.map { it.id }
        assertEquals(3, ids1.toSet().size)

        player.play(listOf(a))
        val q2 = player.queue.first { it.entries.size == 1 }
        assertTrue(q2.entries.single().id !in ids1)
    }

    @Test
    fun `play shuffled puts startAt first and mixes the remaining entries`() = runTest {
        val items = (1..8).map { track("t$it") }
        val player = harness.run { player(random = Random(7)) }

        player.play(items, startAt = 3, shuffled = true)
        player.state.first { it.status == Status.PLAYING && it.shuffled }

        val q = player.queue.value
        assertEquals(0, q.current)
        assertEquals(items[3].id, q.entries.first().item.id)
        assertEquals(items.map { it.id }.toSet(), q.entries.map { it.item.id }.toSet())
        val unshuffledRest = items.filterIndexed { i, _ -> i != 3 }.map { it.id }
        assertNotEquals(unshuffledRest, q.entries.drop(1).map { it.item.id })
    }

    @Test
    fun `without a start, the first one plays, or any of them when shuffled`() = runTest {
        val items = (1..8).map { track("t$it") }
        val player = harness.run { player() }
        fun played(shuffled: Boolean): String? {
            player.play(items, shuffled = shuffled)
            runCurrent()
            assertEquals(
                items.map { it.id },
                (player.playQueue.original ?: player.playQueue.entries).map { it.item.id },
            )
            return player.state.value.current?.item?.id?.value
        }
        repeat(5) { assertEquals("t1", played(shuffled = false)) }
        assertTrue(List(20) { played(shuffled = true) }.toSet().size > 3)
    }

    @Test
    fun `shuffle on and off keeps the current entry sounding and restores original order`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val items = (1..8).map { track("t$it") }
            val player = harness.run { player(sound = sound, random = Random(11)) }

            player.play(items, startAt = 2)
            player.state.first {
                it.status == Status.PLAYING && it.current?.item?.id == items[2].id
            }
            val currentEntry = player.state.value.current!!
            val loadsBefore = sound.loads.size

            player.shuffle(true)
            player.state.first { it.shuffled }
            assertEquals(0, player.queue.value.current)
            assertEquals(currentEntry, player.queue.value.entries.first())
            val others = player.queue.value.entries.drop(1).map { it.item }
            assertEquals(items.toSet() - items[2], others.toSet())
            assertNotEquals(items - items[2], others)
            assertEquals(currentEntry, player.state.value.current)
            assertEquals(Status.PLAYING, player.state.value.status)
            assertEquals(loadsBefore, sound.loads.size)

            player.shuffle(false)
            player.state.first { !it.shuffled }
            assertEquals(items.map { it.id }, player.queue.value.entries.map { it.item.id })
            assertEquals(2, player.queue.value.current)
            assertEquals(currentEntry, player.state.value.current)
            assertEquals(Status.PLAYING, player.state.value.status)
            assertEquals(loadsBefore, sound.loads.size)
        }

    @Test
    fun `while shuffled, move changes only shown order while add and remove change both`() =
        runTest {
            val a = track("a")
            val b = track("b")
            val c = track("c")
            val d = track("d")
            val x = track("x")
            val y = track("y")
            val player = harness.run { player(random = Random(11)) }

            player.play(listOf(a, b, c, d), startAt = 1)
            player.state.first { it.status == Status.PLAYING }
            val entryC = player.queue.value.entries[2].id

            player.shuffle(true)
            player.state.first { it.shuffled }

            player.addNext(listOf(x))
            player.queue.first { it.entries.getOrNull(1)?.item?.id == x.id }

            player.addLast(listOf(y))
            val entryY = player.queue.first { it.entries.last().item.id == y.id }.entries.last().id

            player.remove(entryC)
            val entryX =
                player.queue
                    .first { q -> q.entries.none { it.id == entryC } }
                    .entries
                    .first { it.item.id == x.id }
                    .id

            player.move(entryY, before = entryX)
            val shown = player.queue.first { it.entries[1].id == entryY }
            assertEquals(listOf(b.id, y.id, x.id), shown.entries.take(3).map { it.item.id })

            player.shuffle(false)
            player.state.first { !it.shuffled }
            assertEquals(
                listOf(a.id, b.id, x.id, d.id, y.id),
                player.queue.value.entries.map { it.item.id },
            )
            assertEquals(1, player.queue.value.current)
            assertEquals(b.id, player.state.value.current?.item?.id)
        }

    @Test
    fun `removing a duplicate entry while shuffled removes only that occurrence from both orders`() =
        runTest {
            val a = track("a")
            val b = track("b")
            val player = harness.run { player(random = Random(3)) }

            player.play(listOf(a, b, a), startAt = 2)
            player.state.first { it.status == Status.PLAYING }
            val (a1, _, a2) = player.queue.value.entries

            player.shuffle(true)
            player.state.first { it.shuffled }
            player.remove(a1.id)
            player.queue.first { it.entries.size == 2 }

            player.shuffle(false)
            player.state.first { !it.shuffled }
            assertEquals(listOf(b.id, a.id), player.queue.value.entries.map { it.item.id })
            assertEquals(a2, player.state.value.current)
            assertEquals(1, player.queue.value.current)
        }

    @Test
    fun `removing the current entry moves to the next one and keeps playing only if playing`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val (a, b, c) = listOf(track("a"), track("b"), track("c"))
            val player = harness.run { player(sound = sound) }

            player.play(listOf(a, b, c))
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }
            val firstId = player.queue.value.entries[0].id

            player.remove(firstId)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == b.id }
            assertEquals(0, player.queue.value.current)

            player.pause()
            player.state.first { it.status == Status.PAUSED }
            val secondId = player.queue.value.entries[0].id

            player.remove(secondId)
            player.queue.first { it.entries.size == 1 }
            player.state.first { it.current?.item?.id == c.id }
            runCurrent()
            assertEquals(Status.PAUSED, player.state.value.status)
        }

    @Test
    fun `removing the last entry wraps on repeat ALL and otherwise pauses at the previous entry`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val (a, b, c, d) = listOf(track("a"), track("b"), track("c"), track("d"))
            val player = harness.run { player(sound = sound) }

            player.play(listOf(a, b, c, d), startAt = 3)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == d.id }
            player.repeat(Repeat.ALL)
            player.state.first { it.repeat == Repeat.ALL }

            player.remove(player.queue.value.entries[3].id)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }
            assertEquals(0, player.queue.value.current)

            player.repeat(Repeat.OFF)
            player.jump(player.queue.value.entries[2].id)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == c.id }
            sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 45_000, true))
            player.state.first { it.clock.positionMs == 45_000L }

            player.remove(player.queue.value.entries[2].id)
            player.state.first { it.current?.item?.id == b.id && it.status == Status.PAUSED }
            assertEquals(0L, player.state.value.clock.positionMs)
        }

    @Test
    fun `removing the only remaining entry empties the queue and stops`() = runTest {
        val sound = FakeSound(autoStart = true)
        val a = track("a")
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a))
        player.state.first { it.status == Status.PLAYING }
        val only = player.queue.value.entries.single().id

        player.remove(only)
        player.state.first { it.status == Status.STOPPED && it.current == null }
        assertEquals(emptyList(), player.queue.value.entries)
        assertEquals(-1, player.queue.value.current)
        assertTrue(sound.calls.value.any { it is SoundCall.Stop })
    }

    @Test
    fun `removing a non-current entry keeps the current one sounding`() = runTest {
        val sound = FakeSound(autoStart = true)
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a, b, c), startAt = 1)
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == b.id }
        val loadsBefore = sound.loads.size
        val (firstId, currentId, _) = player.queue.value.entries.map { it.id }

        player.remove(firstId)
        player.queue.first { it.entries.size == 2 }
        assertEquals(0, player.queue.value.current)
        assertEquals(currentId, player.state.value.current?.id)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(loadsBefore, sound.loads.size)
    }

    @Test
    fun `move places an entry before another or last when null and ignores unknown entries`() =
        runTest {
            val player = harness.run { player() }
            player.play(listOf(track("a"), track("b"), track("c"), track("d")), startAt = 1)
            player.state.first { it.status == Status.PLAYING }
            val (ea, eb, ec, ed) = player.queue.value.entries.map { it.id }

            player.move(ed, before = ec)
            player.queue.first { it.entries.map { e -> e.id } == listOf(ea, eb, ed, ec) }
            assertEquals(1, player.queue.value.current)

            // To hear it again.
            player.move(ea, before = null)
            player.queue.first { it.entries.map { e -> e.id } == listOf(eb, ed, ec, ea) }
            assertEquals(0, player.queue.value.current)

            player.move(EntryId("unknown"), before = eb)
            player.move(ed, before = EntryId("unknown"))
            runCurrent()
            assertEquals(listOf(eb, ed, ec, ea), player.queue.value.entries.map { it.id })
        }

    @Test
    fun `a move asked before the queue went on makes nothing unheard`() = runTest {
        val player = harness.run { player() }
        fun shown() = player.queue.value.entries.joinToString(" ") { it.item.id.value }
        player.play(listOf("a", "b", "c", "d", "e").map { track(it) })
        player.state.first { it.status == Status.PLAYING }
        val (_, b, c, _, e) = player.queue.value.entries

        // The next one plays before the engine reads the move.
        player.next()
        player.move(e.id, before = b.id)
        runCurrent()
        assertEquals("a b e c d", shown())
        assertEquals(b, player.state.value.current)

        player.next()
        player.next()
        player.move(c.id, before = null)
        runCurrent()
        assertEquals("a b e c d", shown())
        assertEquals(c, player.state.value.current)
    }

    @Test
    fun `jump plays the chosen entry and ignores unknown ids`() = runTest {
        val sound = FakeSound(autoStart = true)
        val a = track("a")
        val b = track("b")
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a, b, a))
        player.state.first { it.status == Status.PLAYING }
        val secondA = player.queue.value.entries[2]

        player.jump(secondA.id)
        player.state.first { it.current == secondA && it.status == Status.PLAYING }
        assertEquals(2, player.queue.value.current)

        val loadsBefore = sound.loads.size
        player.jump(EntryId("missing"))
        runCurrent()
        assertEquals(secondA, player.state.value.current)
        assertEquals(loadsBefore, sound.loads.size)
    }

    @Test
    fun `addNext and addLast on an empty queue select the first entry without playing`() = runTest {
        val sound = FakeSound(autoStart = true)
        val opener = FakeOpener()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b) = listOf(track("a"), track("b"))

        player.addNext(listOf(a, b))
        player.queue.first { it.entries.size == 2 }
        runCurrent()
        assertEquals(0, player.queue.value.current)
        assertEquals(a.id, player.state.value.current?.item?.id)
        assertEquals(Status.PAUSED, player.state.value.status)
        assertEquals(0, opener.calls.value.size)
        assertEquals(0, sound.loads.size)

        player.resume()
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }

        val sound2 = FakeSound(autoStart = true)
        val opener2 = FakeOpener()
        val harness2 = PlaybackHarness()
        try {
            val player2 = harness2.run { player(sound = sound2, opener = opener2) }
            player2.addLast(listOf(a, b))
            player2.queue.first { it.entries.size == 2 }
            runCurrent()
            assertEquals(0, player2.queue.value.current)
            assertEquals(a.id, player2.state.value.current?.item?.id)
            assertEquals(0, opener2.calls.value.size)
            assertEquals(0, sound2.loads.size)
        } finally {
            harness2.close()
        }
    }
}
