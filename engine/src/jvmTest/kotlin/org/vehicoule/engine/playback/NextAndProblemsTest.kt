package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class NextAndProblemsTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `next track is prepared while playing and Started switches without a new load`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))

        player.play(listOf(a, b, c))
        val loadA = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(loadA, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }

        val prepB = sound.awaitPrepares(1).last()
        assertTrue(prepB.load > loadA)
        assertEquals("file:///b.ogg", prepB.media?.location)

        val loadsBefore = sound.loads.size
        sound.emit(SoundEvent.Started(prepB.load))
        player.state.first { it.current?.item?.id == b.id }
        assertEquals(1, player.queue.value.current)
        assertEquals(loadsBefore, sound.loads.size)

        // Late event from A is now dropped, while events for B's prepared load are accepted.
        sound.emit(SoundEvent.Moved(loadA, 0, 99_000, false))
        sound.emit(SoundEvent.Moved(prepB.load, 0, 5_000, true))
        player.state.first { it.clock.positionMs == 5_000L && it.status == Status.PLAYING }

        // C is prepared next with a higher load number.
        val prepC =
            sound.calls
                .first { calls ->
                    calls.filterIsInstance<SoundCall.Prepare>().any {
                        it.media?.location == "file:///c.ogg"
                    }
                }
                .filterIsInstance<SoundCall.Prepare>()
                .last()
        assertTrue(prepC.load > prepB.load)
    }

    @Test
    fun `next plays the prepared track without opening it again, and survives its loss`() =
        runTest {
            val sound = FakeSound()
            val opened = mutableListOf<String>()
            val opener = FakeOpener { id, _ ->
                opened += id.value
                Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
            }
            val player = harness.run { player(sound = sound, opener = opener) }
            player.play(listOf(track("a"), track("b"), track("c")))
            val loadA = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(loadA, 0, 9_000, true))
            val prepB = sound.awaitPrepares(1).last()

            player.next()
            assertEquals(prepB.load, sound.awaitSkip().load)
            assertEquals(ItemId("b"), player.state.value.current?.item?.id)
            assertEquals(listOf("a", "b"), opened)
            assertEquals(1, sound.prepares.size)
            // It went there by itself at the same moment.
            sound.emit(SoundEvent.Started(prepB.load))
            sound.emit(SoundEvent.Moved(loadA, 0, 9_500, true))
            sound.emit(SoundEvent.Moved(prepB.load, 0, 200, true))
            player.state.first { it.clock.positionMs == 200L && it.status == Status.PLAYING }
            assertEquals(ItemId("b"), player.state.value.current?.item?.id)

            // The next one is lost just before: it is opened again.
            val prepC = sound.calls.first { sound.prepares.last().load > prepB.load }
            assertTrue(prepC.isNotEmpty())
            val loadC = sound.prepares.last().load
            player.next()
            sound.calls.first { it.last() == SoundCall.Skip(loadC) }
            sound.emit(SoundEvent.Failed(loadC, Problem.UNAVAILABLE, expired = false))
            assertEquals("file:///c.ogg", sound.awaitLoads(2).last().media.location)
            assertEquals(Status.LOADING, player.state.value.status)
        }

    @Test
    fun `editing queue, repeat or sleep re-prepares the new next track or null`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val (a, b, x) = listOf(track("a"), track("b"), track("x"))

        player.play(listOf(a, b))
        val loadA = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(loadA, 0, 0, true))
        sound.awaitPrepares(1)
        assertEquals("file:///b.ogg", sound.prepares.last().media?.location)

        // addNext changes what comes next -> prepares x.
        player.addNext(listOf(x))
        sound.calls.first { calls ->
            calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media?.location ==
                "file:///x.ogg"
        }

        // sleep(EndOfItem) clears preparation to null.
        player.sleep(Sleep.EndOfItem)
        sound.calls.first { calls ->
            calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media == null
        }

        // Clearing sleep prepares x again.
        player.sleep(null)
        sound.calls.first { calls ->
            calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media?.location ==
                "file:///x.ogg"
        }

        // Jump to last entry (b): repeat OFF prepares null, repeat ALL prepares a.
        val lastEntry = player.queue.value.entries.last().id
        player.jump(lastEntry)
        val loadB = sound.awaitLoads(2).last().load
        sound.emit(SoundEvent.Moved(loadB, 0, 0, true))
        player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }

        player.repeat(Repeat.ALL)
        sound.calls.first { calls ->
            calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media?.location ==
                "file:///a.ogg"
        }

        player.repeat(Repeat.OFF)
        sound.calls.first { calls ->
            calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media == null
        }
    }

    @Test
    fun `track with expiresAtMs is prepared only in last 60 s or when it outlives current track`() =
        runTest {
            val a = track("a", durationMs = 200_000)
            val bLong = track("b-long")
            val bShort = track("b-short")

            val opener = FakeOpener { id, _ ->
                val now = harness.run { nowMs() }
                when (id) {
                    bLong.id ->
                        Answer.Ok(
                            Playable(Media("file:///b-long.ogg"), expiresAtMs = now + 300_000),
                        )
                    bShort.id ->
                        Answer.Ok(
                            Playable(Media("file:///b-short.ogg"), expiresAtMs = now + 80_000),
                        )
                    else -> Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
                }
            }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }

            // Outlives current track (300 s > 200 s): prepared immediately.
            player.play(listOf(a, bLong))
            val load1 = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(load1, 0, 0, true))
            sound.calls.first { calls ->
                calls.filterIsInstance<SoundCall.Prepare>().any {
                    it.media?.location == "file:///b-long.ogg"
                }
            }

            // Does NOT outlive current track (80 s < 200 s): not prepared until last 60 s.
            player.play(listOf(a, bShort))
            val load2 = sound.awaitLoads(2).last().load
            val preparesBefore = sound.prepares.size
            sound.emit(SoundEvent.Moved(load2, 0, 0, true))
            runCurrent()
            assertTrue(
                sound.prepares.drop(preparesBefore).none {
                    it.media?.location == "file:///b-short.ogg"
                },
            )

            // At 100 s (100 s remaining > 60 s and > 80 s TTL): still not prepared.
            advanceTimeBy(100_000)
            sound.emit(SoundEvent.Moved(load2, 0, 100_000, true))
            runCurrent()
            assertTrue(
                sound.prepares.drop(preparesBefore).none {
                    it.media?.location == "file:///b-short.ogg"
                },
            )

            // At 150 s (50 s remaining <= 60 s): now prepared!
            advanceTimeBy(50_000)
            sound.emit(SoundEvent.Moved(load2, 0, 150_000, true))
            sound.calls.first { calls ->
                calls.filterIsInstance<SoundCall.Prepare>().drop(preparesBefore).any {
                    it.media?.location == "file:///b-short.ogg"
                }
            }
        }

    @Test
    fun `failed preparation waits 10 s without showing a problem and manual next bypasses cooldown`() =
        runTest {
            val opener = FakeOpener { id, _ ->
                if (id == ItemId("b")) Answer.Failed(Problem.UNAVAILABLE)
                else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
            }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }
            val (a, b) = listOf(track("a"), track("b"))

            player.play(listOf(a, b))
            val loadA = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(loadA, 0, 1_000, true))
            opener.calls.first { calls -> calls.count { it.item == b.id } == 1 }
            runCurrent()
            assertNull(player.state.value.problem)

            // Ticks before 10 s must not retry preparation.
            repeat(4) { step ->
                advanceTimeBy(2_000)
                sound.emit(SoundEvent.Moved(loadA, 0, 3_000L + step * 2_000L, true))
                runCurrent()
            }
            assertEquals(1, opener.calls.value.count { it.item == b.id })
            assertNull(player.state.value.problem)

            // After 10 s, preparation retries.
            advanceTimeBy(2_500)
            sound.emit(SoundEvent.Moved(loadA, 0, 11_500, true))
            opener.calls.first { calls -> calls.count { it.item == b.id } >= 2 }
            runCurrent()
            assertNull(player.state.value.problem)

            // Manual next() during cooldown bypasses it immediately and surfaces the problem.
            val callsBeforeNext = opener.calls.value.count { it.item == b.id }
            player.next()
            opener.calls.first { calls -> calls.count { it.item == b.id } > callsBeforeNext }
            player.state.first { it.problem == Problem.UNAVAILABLE }
        }

    @Test
    fun `Failed with expired true refreshes fresh at same position at most twice per load`() =
        runTest {
            var generation = 0
            val opener = FakeOpener { id, _ ->
                generation++
                Answer.Ok(Playable(Media("file:///${id.value}-v$generation.ogg")))
            }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }

            player.play(listOf(track("a")))
            val load1 = sound.awaitLoads(1).last()
            sound.emit(SoundEvent.Moved(load1.load, 0, 42_000, true))
            player.state.first { it.status == Status.PLAYING && it.clock.positionMs == 42_000L }

            // 1st expiry refresh.
            sound.emit(SoundEvent.Failed(load1.load, Problem.UNAVAILABLE, expired = true))
            val load2 = sound.awaitLoads(2).last()
            assertEquals(42_000L, load2.startMs)
            assertEquals(true, load2.play)
            assertEquals(true, opener.calls.value.last().fresh)
            assertNull(player.state.value.problem)
            sound.emit(SoundEvent.Moved(load2.load, 0, 42_000, true))
            player.state.first { it.status == Status.PLAYING }

            // 2nd expiry refresh.
            sound.emit(SoundEvent.Failed(load2.load, Problem.UNAVAILABLE, expired = true))
            val load3 = sound.awaitLoads(3).last()
            assertEquals(42_000L, load3.startMs)
            assertEquals(true, opener.calls.value.last().fresh)
            assertNull(player.state.value.problem)
            sound.emit(SoundEvent.Moved(load3.load, 0, 42_000, true))
            player.state.first { it.status == Status.PLAYING }

            // 3rd expiry failure exceeds limit of 2 -> real failure, no 4th load.
            sound.emit(SoundEvent.Failed(load3.load, Problem.UNAVAILABLE, expired = true))
            player.state.first { it.problem == Problem.UNAVAILABLE && it.status == Status.PAUSED }
            assertEquals(3, sound.loads.size)
        }

    @Test
    fun `30 s of good sound resets the expiry refresh count`() = runTest {
        val opener = FakeOpener()
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }

        player.play(listOf(track("a")))
        val load1 = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(load1, 0, 10_000, true))
        player.state.first { it.status == Status.PLAYING }

        // Use both expiry retries.
        sound.emit(SoundEvent.Failed(load1, Problem.UNAVAILABLE, expired = true))
        val load2 = sound.awaitLoads(2).last().load
        sound.emit(SoundEvent.Moved(load2, 0, 10_000, true))
        player.state.first { it.status == Status.PLAYING }

        sound.emit(SoundEvent.Failed(load2, Problem.UNAVAILABLE, expired = true))
        val load3 = sound.awaitLoads(3).last().load
        sound.emit(SoundEvent.Moved(load3, 0, 10_000, true))
        player.state.first { it.status == Status.PLAYING }

        // 31 s of steady playback resets the counter.
        for (i in 1..16) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load3, 0, 10_000L + i * 2_000L, true))
            runCurrent()
        }

        // Another expiry failure now refreshes instead of failing.
        sound.emit(SoundEvent.Failed(load3, Problem.UNAVAILABLE, expired = true))
        val load4 = sound.awaitLoads(4).last()
        assertEquals(true, opener.calls.value.last().fresh)
        assertTrue(load4.startMs >= 40_000L)
        assertNull(player.state.value.problem)
    }

    @Test
    fun `passed Playable expiresAtMs opens again with fresh true`() = runTest {
        var calls = 0
        val opener = FakeOpener { id, fresh ->
            calls++
            val now = harness.run { nowMs() }
            if (!fresh && calls == 1) {
                // Already expired on open.
                Answer.Ok(Playable(Media("file:///stale.ogg"), expiresAtMs = now - 1_000))
            } else if (calls == 2) {
                // Valid for 10 s.
                Answer.Ok(Playable(Media("file:///short.ogg"), expiresAtMs = now + 10_000))
            } else {
                Answer.Ok(
                    Playable(Media("file:///${id.value}-fresh.ogg"), expiresAtMs = now + 600_000),
                )
            }
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }

        player.play(listOf(track("a")))
        val load1 = sound.awaitLoads(1).single()
        assertEquals("file:///short.ogg", load1.media.location)
        assertEquals(true, opener.calls.value.last().fresh)

        sound.emit(SoundEvent.Moved(load1.load, 0, 20_000, true))
        player.state.first { it.status == Status.PLAYING && it.clock.positionMs == 20_000L }

        // Pause, let expiresAtMs pass, then resume: must reopen fresh at 20_000.
        player.pause()
        sound.emit(SoundEvent.Moved(load1.load, 0, 20_000, false))
        player.state.first { it.status == Status.PAUSED }

        advanceTimeBy(60_000)
        player.resume()
        val load2 = sound.awaitLoads(2).last()
        assertEquals("file:///a-fresh.ogg", load2.media.location)
        assertEquals(20_000L, load2.startMs)
        assertEquals(true, opener.calls.value.last().fresh)
    }

    @Test
    fun `other Failed retries once after 500 ms with fresh true then becomes a real failure`() =
        runTest {
            val opener = FakeOpener()
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }

            player.play(listOf(track("a")))
            val load1 = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(load1, 0, 20_000, true))
            player.state.first { it.status == Status.PLAYING }

            sound.emit(SoundEvent.Failed(load1, Problem.UNAVAILABLE, expired = false))
            advanceTimeBy(499)
            runCurrent()
            assertEquals(1, sound.loads.size)

            advanceTimeBy(1)
            val load2 = sound.awaitLoads(2).last()
            assertEquals(20_000L, load2.startMs)
            assertEquals(true, opener.calls.value.last().fresh)
            assertNull(player.state.value.problem)

            // Second failure does not retry again.
            sound.emit(SoundEvent.Failed(load2.load, Problem.UNAVAILABLE, expired = false))
            player.state.first { it.problem == Problem.UNAVAILABLE && it.status == Status.PAUSED }
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, sound.loads.size)
        }

    @Test
    fun `OFFLINE and TOO_MANY_REQUESTS stay paused on the entry and resume retries`() = runTest {
        var problem: Problem? = Problem.OFFLINE
        val opener = FakeOpener { id, _ ->
            problem?.let { Answer.Failed(it) }
                ?: Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b) = listOf(track("a"), track("b"))

        player.play(listOf(a, b))
        player.state.first { it.problem == Problem.OFFLINE && it.status == Status.PAUSED }
        assertEquals(a.id, player.state.value.current?.item?.id)
        assertEquals(0, player.queue.value.current)

        problem = Problem.TOO_MANY_REQUESTS
        player.resume()
        player.state.first { it.problem == Problem.TOO_MANY_REQUESTS && it.status == Status.PAUSED }
        assertEquals(a.id, player.state.value.current?.item?.id)

        problem = null
        player.resume()
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, 0, true))
        val recovered = player.state.first { it.status == Status.PLAYING }
        assertNull(recovered.problem)
        assertEquals(a.id, recovered.current?.item?.id)
    }

    @Test
    fun `other failures move to the next entry and still say which one failed`() = runTest {
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("a")) Answer.Failed(Problem.NOT_FOUND)
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b) = listOf(track("a"), track("b"))

        player.play(listOf(a, b))
        val loadB = sound.awaitLoads(1).single()
        runCurrent()
        assertEquals("file:///b.ogg", loadB.media.location)
        assertEquals(b.id, player.state.value.current?.item?.id)
        assertEquals(Problem.NOT_FOUND, player.state.value.problem)

        sound.emit(SoundEvent.Moved(loadB.load, 0, 0, true))
        val playing = player.state.first { it.status == Status.PLAYING }
        assertEquals(Problem.NOT_FOUND, playing.problem)
        assertEquals(a.id, playing.failed?.item?.id)
        assertEquals(b.id, playing.current?.item?.id)
    }

    @Test
    fun `auto-advance stops paused after 5 consecutive failures or when every entry fails`() =
        runTest {
            val opener = FakeOpener { _, _ -> Answer.Failed(Problem.UNAVAILABLE) }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }

            // 7 tracks all failing: must stop after 5 in a row without trying t6 or t7.
            val seven = (1..7).map { track("t$it") }
            player.play(seven)
            player.state.first { it.status == Status.PAUSED && it.problem == Problem.UNAVAILABLE }
            runCurrent()
            val openedSeven = opener.calls.value.map { it.item }.distinct()
            assertEquals(5, openedSeven.size)
            assertTrue(ItemId("t6") !in openedSeven)
            assertTrue(ItemId("t7") !in openedSeven)

            // 3 tracks with Repeat.ALL all failing: must stop once every entry failed.
            val opener2 = FakeOpener { _, _ -> Answer.Failed(Problem.PLUGIN_FAILED) }
            val harness2 = PlaybackHarness()
            try {
                val player2 = harness2.run { player(sound = FakeSound(), opener = opener2) }
                player2.restored()
                player2.repeat(Repeat.ALL)
                player2.play(listOf(track("x1"), track("x2"), track("x3")))
                player2.state.first {
                    it.status == Status.PAUSED && it.problem == Problem.PLUGIN_FAILED
                }
                runCurrent()
                assertEquals(Repeat.ALL, player2.state.value.repeat)
                assertEquals(
                    listOf("x1", "x2", "x3"),
                    opener2.calls.value.map { it.item.value },
                )
            } finally {
                harness2.close()
            }
        }

    @Test
    fun `a new play clears problem immediately`() = runTest {
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("bad")) Answer.Failed(Problem.OFFLINE)
            else Answer.Ok(Playable(Media("file:///good.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }

        player.play(listOf(track("bad")))
        player.state.first { it.problem == Problem.OFFLINE }

        player.play(listOf(track("good")))
        player.state.first { it.current?.item?.id == ItemId("good") && it.problem == null }
    }
}
