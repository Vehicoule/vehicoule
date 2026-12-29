package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class TransportTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `commands return at once and are applied in call order`() = runTest {
        val gate = CompletableDeferred<Answer<Playable>>()
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("c")) gate.await()
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))

        // All commands return immediately even though opener for c is suspended.
        player.play(listOf(a))
        player.addLast(listOf(b))
        player.addNext(listOf(c))
        player.next()
        player.pause()

        player.queue.first { it.entries.map { e -> e.item.id } == listOf(a.id, c.id, b.id) }
        player.state.first { it.current?.item?.id == c.id }
        gate.complete(Answer.Ok(Playable(Media("file:///c.ogg"))))

        val loads = sound.awaitLoads(1)
        val lastLoad = loads.last()
        assertEquals("file:///c.ogg", lastLoad.media.location)
        assertEquals(false, lastLoad.play)
    }

    @Test
    fun `each load has an increasing number and late, duplicated or out-of-order events are dropped`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }
            val (a, b, c) =
                listOf(
                    track("a", durationMs = 100_000),
                    track("b", durationMs = 200_000),
                    track("c"),
                )

            player.play(listOf(a, b, c))
            val load1 = sound.awaitLoads(1).last().load
            sound.emit(SoundEvent.Moved(load1, 0, 1_000, true))
            player.state.first { it.status == Status.PLAYING }

            player.next()
            val load2 = sound.awaitLoads(2).last().load
            assertTrue(load2 > load1)
            sound.emit(SoundEvent.Moved(load2, 0, 10_000, true))
            player.state.first {
                it.status == Status.PLAYING &&
                    it.current?.item?.id == b.id &&
                    it.clock.positionMs == 10_000L
            }

            // Late events from load1 and out-of-order events from an unknown future load.
            sound.emit(SoundEvent.Moved(load1, 0, 99_000, false))
            sound.emit(SoundEvent.Length(load1, 12_345))
            sound.emit(SoundEvent.Stalled(load1))
            sound.emit(SoundEvent.Failed(load1, Problem.UNAVAILABLE, expired = false))
            sound.emit(SoundEvent.Ended(load1, 0))
            sound.emit(SoundEvent.Started(load2 + 999))
            sound.emit(SoundEvent.Moved(load2 + 999, 0, 50_000, false))
            runCurrent()

            val state = player.state.value
            assertEquals(b.id, state.current?.item?.id)
            assertEquals(Status.PLAYING, state.status)
            assertEquals(10_000L, state.clock.positionMs)
            assertEquals(200_000L, state.durationMs)
            assertNull(state.problem)

            // Duplicated Ended for load2 must advance only once (to c), not twice.
            sound.emit(SoundEvent.Ended(load2, 0))
            sound.emit(SoundEvent.Ended(load2, 0))
            val load3 = sound.awaitLoads(3).last().load
            assertTrue(load3 > load2)
            runCurrent()
            assertEquals(c.id, player.state.value.current?.item?.id)
        }

    @Test
    fun `superseded Opener calls are cancelled and their late results are dropped`() = runTest {
        val gateA = CompletableDeferred<Answer<Playable>>()
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("a")) gateA.await() else Answer.Ok(Playable(Media("file:///b.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b) = listOf(track("a"), track("b"))

        player.play(listOf(a))
        opener.awaitCalls(1)

        player.play(listOf(b))
        val loads = sound.awaitLoads(1)
        assertEquals("file:///b.ogg", loads.single().media.location)
        opener.cancelled.first { calls -> calls.any { it.item == a.id } }

        // Even if gateA completes now, A must never be loaded.
        gateA.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))
        runCurrent()
        assertEquals(listOf("file:///b.ogg"), sound.loads.map { it.media.location })
    }

    @Test
    fun `quick play followed by play only loads the last one`() = runTest {
        val gateA = CompletableDeferred<Answer<Playable>>()
        val gateB = CompletableDeferred<Answer<Playable>>()
        val gateC = CompletableDeferred<Answer<Playable>>()
        val opener = FakeOpener { id, _ ->
            when (id.value) {
                "a" -> gateA.await()
                "b" -> gateB.await()
                else -> gateC.await()
            }
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))

        player.play(listOf(a))
        player.play(listOf(b))
        player.play(listOf(c))
        runCurrent()
        gateC.complete(Answer.Ok(Playable(Media("file:///c.ogg"))))

        val loads = sound.awaitLoads(1)
        runCurrent()
        assertEquals(listOf("file:///c.ogg"), loads.map { it.media.location })
        assertEquals(c.id, player.state.value.current?.item?.id)
    }

    @Test
    fun `pause while opening loads with play false`() = runTest {
        val gate = CompletableDeferred<Answer<Playable>>()
        val opener = FakeOpener { _, _ -> gate.await() }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }

        player.play(listOf(track("a")))
        opener.awaitCalls(1)
        player.pause()
        runCurrent()
        gate.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))

        val load = sound.awaitLoads(1).single()
        runCurrent()
        assertEquals(false, load.play)
        assertEquals(Status.PAUSED, player.state.value.status)
    }

    @Test
    fun `seek while opening loads at that position and seek(0) overrides a resume position`() =
        runTest {
            var gate = CompletableDeferred<Answer<Playable>>()
            val opener = FakeOpener { _, _ -> gate.await() }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }
            val a = track("a")

            player.play(listOf(a))
            opener.awaitCalls(1)
            player.seek(31_000)
            runCurrent()
            assertTrue(sound.seeks.isEmpty())
            gate.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))

            val load1 = sound.awaitLoads(1).single()
            assertEquals(31_000L, load1.startMs)
            assertTrue(sound.seeks.isEmpty())
            sound.emit(SoundEvent.Moved(load1.load, 0, 42_000, true))
            player.state.first { it.status == Status.PLAYING && it.clock.positionMs == 42_000L }

            // Stop at 42 s, then resume and seek(0) while opening: startMs must be 0, not 42 s.
            player.stop()
            player.state.first { it.status == Status.STOPPED }
            gate = CompletableDeferred()
            player.resume()
            opener.awaitCalls(2)
            player.seek(0)
            runCurrent()
            gate.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))

            val load2 = sound.awaitLoads(2).last()
            assertEquals(0L, load2.startMs)
        }

    @Test
    fun `each seek has a new number, drops older positions, and shows wanted position at once`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }

            player.play(listOf(track("a")))
            val load = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(load, 0, 5_000, true))
            player.state.first { it.status == Status.PLAYING }

            player.seek(40_000)
            val seek1 = sound.awaitSeeks(1).last()
            runCurrent()
            assertTrue(seek1.seek > 0)
            assertEquals(40_000L, seek1.positionMs)
            assertEquals(40_000L, player.state.value.clock.positionMs)

            // Pre-seek position with seek = 0 must be dropped.
            sound.emit(SoundEvent.Moved(load, 0, 6_000, true))
            runCurrent()
            assertEquals(40_000L, player.state.value.clock.positionMs)

            player.seek(80_000)
            val seek2 = sound.awaitSeeks(2).last()
            runCurrent()
            assertTrue(seek2.seek > seek1.seek)
            assertEquals(80_000L, player.state.value.clock.positionMs)

            // Stale position from seek1 must be dropped; matching seek2 is accepted.
            sound.emit(SoundEvent.Moved(load, seek1.seek, 41_000, true))
            runCurrent()
            assertEquals(80_000L, player.state.value.clock.positionMs)

            sound.emit(SoundEvent.Moved(load, seek2.seek, 81_000, true))
            player.state.first { it.clock.positionMs == 81_000L }
        }

    @Test
    fun `seek after Ended reloads the track at that position instead of calling Sound seek`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }

            player.play(listOf(track("a")))
            val load1 = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(load1, 0, 179_000, true))
            player.state.first { it.status == Status.PLAYING }

            sound.emit(SoundEvent.Ended(load1, 0))
            player.state.first { it.status == Status.ENDED }

            player.seek(15_000)
            val load2 = sound.awaitLoads(2).last()
            assertTrue(load2.load > load1)
            assertEquals(15_000L, load2.startMs)
            assertFalse(load2.play)
            assertTrue(sound.seeks.isEmpty())
        }

    @Test
    fun `an end older than the last seek reopens the track where the seek wanted`() = runTest {
        val sound = FakeSound()
        val (a, b) = listOf(track("a"), track("b"))
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a, b))
        val first = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(first, 0, 170_000, true))
        player.state.first { it.status == Status.PLAYING }

        // The track ended while the seek was on its way: the sound may have dropped it.
        player.seek(15_000)
        sound.awaitSeeks(1)
        sound.emit(SoundEvent.Ended(first, 0))
        val second = sound.awaitLoads(2).last()
        assertEquals(15_000, second.startMs)
        assertTrue(second.play)
        assertEquals(a.id, player.state.value.current?.item?.id)

        // An end with the number of the last seek is a real one.
        sound.emit(SoundEvent.Moved(second.load, 0, 15_000, true))
        player.seek(25_000)
        val seek = sound.awaitSeeks(2).last().seek
        sound.emit(SoundEvent.Ended(second.load, seek))
        sound.awaitLoads(3)
        player.state.first { it.current?.item?.id == b.id }
    }

    @Test
    fun `clock changes on play, pause, seek and drift over 300 ms, never on regular ticks`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }

            player.play(listOf(track("a")))
            val load = sound.awaitLoads(1).single().load
            assertEquals(0f, player.state.value.clock.speed)

            sound.emit(SoundEvent.Moved(load, 0, 10_000, true))
            val playingState = player.state.first { it.status == Status.PLAYING }
            assertEquals(10_000L, playingState.clock.positionMs)
            assertEquals(1f, playingState.clock.speed)
            val stableClock = playingState.clock

            // Regular ticks within 300 ms must not alter clock.
            for (step in 1..3) {
                advanceTimeBy(50)
                sound.emit(SoundEvent.Moved(load, 0, 10_000L + step * 50L, true))
                runCurrent()
                assertEquals(stableClock, player.state.value.clock)
            }

            // Drift > 300 ms updates clock.
            sound.emit(SoundEvent.Moved(load, 0, 11_000, true))
            val drifted = player.state.first { it.clock.positionMs == 11_000L }
            assertEquals(1f, drifted.clock.speed)

            // Stalled drops speed to 0; resuming restores speed to 1.
            sound.emit(SoundEvent.Stalled(load))
            val stalled = player.state.first { it.status == Status.LOADING }
            assertEquals(0f, stalled.clock.speed)

            sound.emit(SoundEvent.Moved(load, 0, 11_000, true))
            assertEquals(1f, player.state.first { it.status == Status.PLAYING }.clock.speed)

            player.pause()
            sound.emit(SoundEvent.Moved(load, 0, 11_000, false))
            assertEquals(0f, player.state.first { it.status == Status.PAUSED }.clock.speed)
        }

    @Test
    fun `status follows loading, stalled, playing, paused, ended and stop keeps queue and position`() =
        runTest {
            val gate = CompletableDeferred<Answer<Playable>>()
            var first = true
            val opener = FakeOpener { _, _ ->
                if (first) {
                    first = false
                    gate.await()
                } else {
                    Answer.Ok(Playable(Media("file:///a.ogg")))
                }
            }
            val sound = FakeSound()
            val player = harness.run { player(sound = sound, opener = opener) }
            val a = track("a")

            assertEquals(Status.STOPPED, player.state.value.status)

            player.play(listOf(a))
            player.state.first { it.status == Status.LOADING }
            gate.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))
            val load1 = sound.awaitLoads(1).single().load
            runCurrent()
            // Still LOADING until the first Moved that plays.
            assertEquals(Status.LOADING, player.state.value.status)

            sound.emit(SoundEvent.Moved(load1, 0, 25_000, true))
            player.state.first { it.status == Status.PLAYING && it.clock.positionMs == 25_000L }

            player.stop()
            player.state.first { it.status == Status.STOPPED }
            assertTrue(sound.calls.value.any { it is SoundCall.Stop })
            assertEquals(listOf(a.id), player.queue.value.entries.map { it.item.id })
            assertEquals(25_000L, player.state.value.clock.positionMs)

            player.resume()
            val load2 = sound.awaitLoads(2).last()
            assertEquals(25_000L, load2.startMs)
            assertEquals(true, load2.play)
        }

    @Test
    fun `unsolicited Moved playing false pauses and Moved playing true plays again`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }

        player.play(listOf(track("a")))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, 5_000, true))
        player.state.first { it.status == Status.PLAYING }

        sound.emit(SoundEvent.Moved(load, 0, 7_000, false))
        val paused = player.state.first { it.status == Status.PAUSED }
        assertEquals(7_000L, paused.clock.positionMs)
        assertEquals(0f, paused.clock.speed)

        sound.emit(SoundEvent.Moved(load, 0, 7_000, true))
        val playing = player.state.first { it.status == Status.PLAYING }
        assertEquals(1f, playing.clock.speed)
    }

    @Test
    fun `durationMs comes from the item at once and then updates from Length`() = runTest {
        val gate = CompletableDeferred<Answer<Playable>>()
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("a")) gate.await() else Answer.Ok(Playable(Media("file:///b.ogg")))
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, opener = opener) }

        player.play(listOf(track("a", durationMs = 180_000)))
        assertEquals(
            180_000L,
            player.state.first { it.current?.item?.id == ItemId("a") }.durationMs,
        )

        gate.complete(Answer.Ok(Playable(Media("file:///a.ogg"))))
        val load1 = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Length(load1, 182_500))
        player.state.first { it.durationMs == 182_500L }

        player.play(listOf(track("b", durationMs = null)))
        assertNull(player.state.first { it.current?.item?.id == ItemId("b") }.durationMs)
        val load2 = sound.awaitLoads(2).last().load
        sound.emit(SoundEvent.Length(load2, 210_000))
        player.state.first { it.durationMs == 210_000L }
    }

    @Test
    fun `play to Sound load for a local file stays under 10 ms`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val sound = FakeSound()
        val player = harness.player(scope = scope, sound = sound)
        try {
            player.restored()
            // Warm up database, coroutines and classes before measuring.
            player.play(listOf(track("warm")))
            withTimeout(5_000) { sound.awaitLoads(1) }
            player.flush()

            val samples =
                (1..5).map { i ->
                    val targetCount = i + 1
                    val start = TimeSource.Monotonic.markNow()
                    player.play(listOf(track("local-$i")))
                    withTimeout(5_000) { sound.awaitLoads(targetCount) }
                    start.elapsedNow()
                }
            val median = samples.sorted()[samples.size / 2]
            assertTrue(median < 10.milliseconds, "median play->load was $median (samples=$samples)")
        } finally {
            scope.cancel()
            scope.coroutineContext.job.join()
        }
    }
}
