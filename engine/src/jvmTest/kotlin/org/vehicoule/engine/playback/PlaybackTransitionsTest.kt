package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackTransitionsTest {
    private val harness = PlaybackHarness()

    @AfterTest fun clean() = runBlocking { harness.close() }

    private suspend fun plays() =
        harness.database.use { playQueries.plays().executeAsList().map { it.played_ms } }

    private fun TestScope.listen(sound: FakeSound, load: Long, from: Long, to: Long) {
        for (at in from..to step 500) {
            sound.emit(SoundEvent.Moved(load, 0, at, true))
            runCurrent()
            advanceTimeBy(500)
        }
    }

    @Test
    fun `previous while the next track takes over goes back to A`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 40_000), track("b")))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 39_000, true))
        val b = sound.awaitPrepares(1).last().load
        player.previous()
        sound.awaitSeeks(1)
        sound.emit(SoundEvent.Started(b))
        sound.emit(SoundEvent.Moved(b, 0, 0, true))
        runCurrent()
        advanceTimeBy(100)
        assertEquals("a", player.state.value.current?.item?.id?.value)
        val again = sound.loads[1]
        assertEquals(sound.loads.first().media.location, again.media.location)
        assertEquals(0L, again.startMs)
        assertEquals(true, again.play)
    }

    @Test
    fun `a withdrawn takeover preserves a paused seek on the outgoing track`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a"), track("b")))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 39_000, true))
        val b = sound.awaitPrepares(1).last().load
        player.remove(player.queue.value.entries.last().id)
        sound.awaitPrepares(2)
        player.seek(12_000)
        player.pause()
        sound.emit(SoundEvent.Started(b))
        runCurrent()
        assertEquals(Status.PAUSED, player.state.value.status)
        assertEquals(12_000L, sound.loads.last().startMs)
        assertEquals(false, sound.loads.last().play)
    }

    @Test
    fun `a repeated track keeps the latest unconfirmed seek`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        player.repeat(Repeat.ONE)
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 39_000, true))
        val repeat = sound.awaitPrepares(1).last().load
        player.seek(5_000)
        player.seek(15_000)
        val first = sound.awaitSeeks(2).first()
        sound.emit(SoundEvent.Moved(a, first.seek, first.positionMs, true))
        sound.emit(SoundEvent.Started(repeat))
        runCurrent()
        assertEquals(15_000L, sound.loads.last().startMs)
    }

    @Test
    fun `seeking to the end lets the prepared track take over without a final sample`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 40_000), track("b")))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 39_000, true))
        val b = sound.awaitPrepares(1).last().load
        player.seek(40_000)
        sound.awaitSeeks(1)
        sound.emit(SoundEvent.Started(b))
        runCurrent()
        assertEquals("b", player.state.value.current?.item?.id?.value)
    }

    @Test
    fun `a confirmed seek allows the next track to take over`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 40_000), track("b")))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 20_000, true))
        val b = sound.awaitPrepares(1).last().load
        player.seek(39_900)
        val seek = sound.awaitSeeks(1).single()
        sound.emit(SoundEvent.Moved(a, seek.seek, seek.positionMs, true))
        sound.emit(SoundEvent.Started(b))
        runCurrent()
        assertEquals("b", player.state.value.current?.item?.id?.value)
        assertEquals(1, sound.loads.size)
    }

    @Test
    fun `a prepared track removed during a pause is forgotten`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a"), track("b"), track("c")))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 1_000, true))
        sound.awaitPrepares(1)
        player.pause()
        sound.emit(SoundEvent.Moved(a, 0, 1_000, false))
        player.state.first { it.status == Status.PAUSED }
        player.remove(player.queue.value.entries[1].id)
        player.queue.first { it.entries.size == 2 }
        runCurrent()
        assertEquals(null, sound.prepares.last().media)
    }

    @Test
    fun `correcting the wall clock does not change the position on stop and resume`() = runTest {
        val sound = FakeSound()
        var wall = harness.baseNowMs
        val player =
            harness.player(
                harness.childScope(backgroundScope.coroutineContext),
                sound,
                now = { wall },
            )
        player.play(listOf(track("a", durationMs = 600_000)))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 40_000, true))
        player.state.first { it.status == Status.PLAYING }
        wall += 120_000
        player.stop()
        player.resume()
        assertEquals(40_000, sound.awaitLoads(2).last().startMs)
    }

    @Test
    fun `flush and resume follow elapsed time across both directions of clock change`() = runTest {
        val sound = FakeSound()
        var wall = harness.baseNowMs
        val player =
            harness.player(
                harness.childScope(backgroundScope.coroutineContext),
                sound,
                now = { wall },
            )
        player.play(listOf(track("a", durationMs = 600_000)))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(a, 0, 40_000, true))
        player.state.first { it.status == Status.PLAYING }
        wall += 120_000
        player.flush()
        assertEquals(40_000L, harness.readSession()?.positionMs)
        advanceTimeBy(750)
        wall -= 240_000
        player.stop()
        player.resume()
        assertEquals(40_750, sound.awaitLoads(2).last().startMs)
    }

    @Test
    fun `a 30 s track paused once then heard to its end counts`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 30_000)))
        val load = sound.awaitLoads(1).single().load
        listen(sound, load, 0, 10_000)
        player.pause()
        sound.emit(SoundEvent.Moved(load, 0, 10_250, false))
        runCurrent()
        player.resume()
        listen(sound, load, 10_250, 29_750)
        sound.emit(SoundEvent.Ended(load, 0))
        player.state.first { it.status == Status.ENDED }
        player.flush()
        assertEquals(listOf(30_000L), plays())
    }

    @Test
    fun `a failed track moved after the current one does not hide the playable one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val opener = FakeOpener { id, _ ->
            if (id == ItemId("b")) gate.await()
            if (id == ItemId("c")) Answer.Ok(Playable(Media("file:///c.ogg")))
            else Answer.Failed(Problem.NOT_FOUND)
        }
        val player = harness.run { player(opener = opener) }
        player.restored()
        player.repeat(Repeat.ALL)
        player.play(listOf(track("a"), track("b"), track("c")))
        player.state.first { it.current?.item?.id?.value == "b" }
        val (a, _, c) = player.queue.value.entries
        player.move(a.id, c.id)
        player.queue.first { it.entries.map { e -> e.item.id.value } == listOf("b", "a", "c") }
        gate.complete(Unit)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("c", player.state.value.current?.item?.id?.value)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(1, opener.calls.value.count { it.item == ItemId("a") })
    }
}
