package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Problem
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

/** The user does something while the player waits for something else. */
@OptIn(ExperimentalCoroutinesApi::class)
class InterruptionsTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `pause while the next track is being prepared still prepares it`() = runTest {
        val sound = FakeSound(autoStart = true)
        val gate = CompletableDeferred<Unit>()
        val opener = FakeOpener { id, _ ->
            if (id.value == "b") gate.await()
            Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val player = harness.run { player(sound = sound, opener = opener) }
        player.play(listOf(track("a"), track("b")))
        opener.awaitCalls(2)
        player.pause()
        player.state.first { it.status == Status.PAUSED }
        gate.complete(Unit)
        assertEquals("file:///b.ogg", sound.awaitPrepares(1).last().media?.location)
    }

    @Test
    fun `a track that fails after a pause does not start the next one`() = runTest {
        val sound = FakeSound()
        val gate = CompletableDeferred<Unit>()
        val opener = FakeOpener { _, _ ->
            gate.await()
            Answer.Failed(Problem.UNAVAILABLE)
        }
        val player = harness.run { player(sound = sound, opener = opener) }
        player.play(listOf(track("a"), track("b")))
        opener.awaitCalls(1)
        player.pause()
        gate.complete(Unit)
        val state = player.state.first { it.problem == Problem.UNAVAILABLE }
        assertEquals("a", state.current?.item?.id?.value)
        assertEquals(Status.PAUSED, state.status)
        runCurrent()
        assertEquals(1, opener.calls.value.size)
    }

    @Test
    fun `a seek while waiting to try again is kept`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, 5_000, true))
        player.state.first { it.status == Status.PLAYING }
        sound.emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
        player.state.first { it.status == Status.LOADING }
        player.seek(90_000)
        runCurrent()
        advanceTimeBy(600)
        assertEquals(90_000L, sound.awaitLoads(2).last().startMs)
    }

    @Test
    fun `adding before the last session is back adds to it`() = runTest {
        val scope = harness.childScope(backgroundScope.coroutineContext)
        val first = harness.run { player(scope = scope) }
        first.restored()
        first.play(listOf(track("a"), track("b")))
        first.state.first { it.status == Status.PLAYING }
        first.flush()
        scope.coroutineContext.job.cancel()
        scope.coroutineContext.job.join()

        val second = harness.run { player() }
        second.addLast(listOf(track("c")))
        second.restored()
        assertEquals(
            listOf("a", "b", "c"),
            second.queue.value.entries.map { it.item.id.value },
        )
    }

    @Test
    fun `a radio that repeats itself is not asked forever`() = runTest {
        val radio = FakeRadio { _, _ ->
            Answer.Ok(ItemList(listOf(track("seed"), track("x")), next = Next("again")))
        }
        val player = harness.run { player(radio = radio) }
        player.playRadio(track("seed"))
        player.queue.first { it.entries.size == 2 }
        radio.awaitCalls(2)
        advanceTimeBy(1_000)
        assertEquals(2, radio.calls.value.size)
    }

    @Test
    fun `opening a film then leaving it at once keeps its place, leaving it later saves the new one`() =
        runTest {
            val film = mediaItem("film", Kind.FILM, durationMs = 100_000)
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }
            player.restored()
            val a = mediaItem("a", Kind.FILM)
            player.play(listOf(film, a))
            val load = sound.awaitLoads(1).last().load
            sound.emit(SoundEvent.Moved(load, 0, 40_000, true))
            player.state.first { it.clock.positionMs == 40_000L }
            player.next()
            player.state.first { it.current?.item?.id?.value == "a" }
            player.flush()
            assertEquals(40_000L, harness.readProgress().single().positionMs)

            player.play(listOf(film, a))
            sound.awaitLoads(3)
            player.pause()
            player.next()
            player.flush()
            assertEquals(40_000L, harness.readProgress().single().positionMs)
        }

    @Test
    fun `a film that follows by itself keeps its place until it is heard`() = runTest {
        val film = mediaItem("film", Kind.FILM, durationMs = 100_000)
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.restored()
        player.play(listOf(film))
        val alone = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(alone, 0, 40_000, true))
        player.state.first { it.clock.positionMs == 40_000L }
        player.pause()
        player.flush()

        player.play(listOf(mediaItem("a", Kind.FILM), film))
        sound.emit(SoundEvent.Moved(sound.awaitLoads(2).last().load, 0, 0, true))
        sound.emit(SoundEvent.Started(sound.awaitPrepares(1).last().load))
        player.state.first { it.current?.item?.id == film.id }
        player.flush()
        assertEquals(40_000L, harness.readProgress().single { it.itemId == "film" }.positionMs)
    }

    @Test
    fun `a change of track that crosses a pause stays paused`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a"), track("b")))
        sound.emit(SoundEvent.Moved(sound.awaitLoads(1).last().load, 0, 0, true))
        val next = sound.awaitPrepares(1).last().load
        player.pause()
        sound.emit(SoundEvent.Started(next))
        val state = player.state.first { it.current?.item?.id?.value == "b" }
        assertEquals(Status.PAUSED, state.status)
        assertEquals(0f, state.clock.speed)
        assertEquals(1, sound.loads.size)
    }

    @Test
    fun `the track before is silent while the next one opens, and nothing follows it`() = runTest {
        val sound = FakeSound()
        val opener = FakeOpener { id, _ ->
            if (id.value == "slow") awaitCancellation()
            Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val player = harness.run { player(sound = sound, opener = opener) }
        player.play(listOf(track("a"), track("b")))
        sound.emit(SoundEvent.Moved(sound.awaitLoads(1).last().load, 0, 0, true))
        sound.awaitPrepares(1)
        player.play(listOf(track("slow")))
        sound.awaitCall { it == SoundCall.Pause }
        assertNull(sound.prepares.last().media)
    }

    @Test
    fun `repeating a track that cannot play goes on with the next one`() = runTest {
        val sound = FakeSound(autoStart = true)
        val opener = FakeOpener { id, _ ->
            if (id.value == "a") Answer.Failed(Problem.NOT_FOUND)
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val player = harness.run { player(sound = sound, opener = opener) }
        player.restored()
        player.repeat(Repeat.ONE)
        player.play(listOf(track("a"), track("b")))
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id?.value == "b" }
    }

    @Test
    fun `going offline saves the exact place`() = runTest {
        val sound = FakeSound()
        var offline = false
        val opener = FakeOpener { id, _ ->
            if (offline) Answer.Failed(Problem.OFFLINE)
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val player = harness.run { player(sound = sound, opener = opener) }
        player.play(listOf(track("a")))
        val load = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(load, 0, 42_000, true))
        player.state.first { it.status == Status.PLAYING }
        advanceTimeBy(500)
        offline = true
        sound.emit(SoundEvent.Failed(load, Problem.OFFLINE, expired = false))
        player.state.first { it.problem == Problem.OFFLINE }
        player.flush()
        assertEquals(player.state.value.clock.positionMs, harness.readSession()?.positionMs)
        assertEquals(42_500L, harness.readSession()?.positionMs)
    }

    @Test
    fun `a pause does not count as sound when a wrong 0 comes at the start`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        player.seek(42_000)
        val load = sound.awaitLoads(1).last()
        // Asked while opening or just after: the place wanted is the same.
        val seek = sound.seeks.lastOrNull()?.seek ?: 0L
        player.stop()
        player.resume()
        val again = sound.awaitLoads(2).last()
        assertEquals(42_000L, again.startMs, "after $load and seek $seek")
        sound.emit(SoundEvent.Moved(again.load, 0, 0, true))
        advanceTimeBy(100)
        player.pause()
        advanceTimeBy(1_000)
        player.resume()
        sound.emit(SoundEvent.Moved(again.load, 0, 0, true))
        player.flush()
        assertEquals(42_000L, harness.readSession()?.positionMs)
    }

    @Test
    fun `a prepared track that fails is prepared again after 10 s`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a"), track("b")))
        val load = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(load, 0, 0, true))
        val first = sound.awaitPrepares(1).last().load
        sound.emit(SoundEvent.Failed(first, Problem.UNAVAILABLE, expired = false))
        advanceTimeBy(11_000)
        sound.emit(SoundEvent.Moved(load, 0, 11_000, true))
        val second = sound.calls.first { sound.prepares.count { it.media != null } == 2 }
        assertEquals("file:///b.ogg", (second.last() as SoundCall.Prepare).media?.location)
        assertNull(player.state.value.problem)
    }

    @Test
    fun `a track of exactly 30 s heard to its end counts`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 30_000)))
        val load = sound.awaitLoads(1).last().load
        for (i in 0..59) {
            sound.emit(SoundEvent.Moved(load, 0, i * 500L, true))
            advanceTimeBy(500)
        }
        sound.emit(SoundEvent.Ended(load, 0))
        player.state.first { it.status == Status.ENDED }
        player.flush()
        assertEquals(1, harness.database.use { playQueries.plays().executeAsList().size })
    }

    @Test
    fun `a late playing does not undo a pause, even when the sound then fails`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        val load = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(load, 0, 1_000, true))
        player.state.first { it.status == Status.PLAYING }

        player.pause()
        player.state.first { it.status == Status.PAUSED }
        sound.emit(SoundEvent.Moved(load, 0, 1_050, true))
        sound.emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))
        val retried = sound.awaitLoads(2).last()

        assertEquals(false, retried.play)
        assertEquals(Status.PAUSED, player.state.value.status)
    }

    @Test
    fun `a late pause does not undo a resume when the sound then fails`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        val load = sound.awaitLoads(1).last().load
        sound.emit(SoundEvent.Moved(load, 0, 1_000, true))
        player.state.first { it.status == Status.PLAYING }

        player.resume()
        sound.emit(SoundEvent.Moved(load, 0, 1_050, false))
        sound.emit(SoundEvent.Failed(load, Problem.UNAVAILABLE, expired = false))

        assertEquals(true, sound.awaitLoads(2).last().play)
    }

    @Test
    fun `a seek past the end stops at the end`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a", durationMs = 40_000)))
        sound.awaitLoads(1)
        player.seek(90_000)
        assertEquals(40_000, sound.awaitSeeks(1).last().positionMs)
    }
}
