package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
            player.play(listOf(film, track("a")))
            val load = sound.awaitLoads(1).last().load
            sound.emit(SoundEvent.Moved(load, 0, 40_000, true))
            player.state.first { it.clock.positionMs == 40_000L }
            player.next()
            player.state.first { it.current?.item?.id?.value == "a" }
            player.flush()
            assertEquals(40_000L, harness.readProgress().single().positionMs)

            player.play(listOf(film, track("a")))
            sound.awaitLoads(3)
            player.pause()
            player.next()
            player.flush()
            assertEquals(40_000L, harness.readProgress().single().positionMs)
        }
}
