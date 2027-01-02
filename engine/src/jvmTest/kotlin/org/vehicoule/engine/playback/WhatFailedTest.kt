package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

/** The screen says what could not be played, even once another one plays. */
@OptIn(ExperimentalCoroutinesApi::class)
class WhatFailedTest {
    private val harness = PlaybackHarness()
    private val sound = FakeSound(autoStart = true)
    private var broken = setOf("bad")
    private val opener = FakeOpener { id, _ ->
        if (id.value in broken) Answer.Failed(Problem.UNAVAILABLE)
        else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
    }
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private fun TestScope.play(vararg items: String) {
        if (!::player.isInitialized) player = harness.run { player(sound = sound, opener = opener) }
        player.play(items.map { track(it) })
        runCurrent()
    }

    private fun TestScope.moved() {
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 1_000, true))
        runCurrent()
    }

    private fun shows(playing: String, failed: String?) {
        val state = player.state.value
        assertEquals(playing, state.current?.item?.id?.value)
        assertEquals(failed, state.failed?.item?.id?.value)
        assertEquals(Problem.UNAVAILABLE.takeIf { failed != null }, state.problem)
    }

    @Test
    fun `it stays while the next one plays, a pause included, and goes at its end`() = runTest {
        play("bad", "b", "c")
        moved()
        shows("b", failed = "bad")
        player.pause()
        player.resume()
        moved()
        shows("b", failed = "bad")
        sound.emit(SoundEvent.Started(sound.prepares.last { it.media != null }.load))
        runCurrent()
        shows("c", failed = null)

        play("bad", "b", "c")
        shows("b", failed = "bad")
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        runCurrent()
        shows("c", failed = null)
    }

    @Test
    fun `it goes when the user plays something else`() = runTest {
        play("bad", "b", "c")
        player.next()
        runCurrent()
        shows("c", failed = null)
        play("bad", "b", "c")
        play("d")
        shows("d", failed = null)
    }

    @Test
    fun `it goes once that one is heard`() = runTest {
        play("bad")
        shows("bad", failed = "bad")
        assertEquals(Status.PAUSED, player.state.value.status)
        broken = emptySet()
        player.resume()
        runCurrent()
        shows("bad", failed = null)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `of several in a row, it is the last one`() = runTest {
        broken = setOf("bad", "worse")
        play("bad", "worse", "c")
        moved()
        shows("c", failed = "worse")
    }

    @Test
    fun `removing it takes the problem away`() = runTest {
        play("bad")
        player.addLast(listOf(track("b")))
        player.remove(player.queue.value.entries.first().id)
        runCurrent()
        shows("b", failed = null)
    }

    @Test
    fun `a radio asked from an album does not replace the queue by the album itself`() = runTest {
        // As the real ones: an album has no file, and the radio starts from a song.
        val opener = FakeOpener { id, _ ->
            if (id.value == "album") Answer.Failed(Problem.NOT_FOUND)
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val radio = FakeRadio { _, _ -> Answer.Failed(Problem.NOT_FOUND) }
        val player = harness.run { player(opener = opener, radio = radio) }
        player.restored()
        player.play(listOf(track("a"), track("b")))
        runCurrent()

        player.playRadio(track("album").copy(kind = Kind.ALBUM))
        runCurrent()

        assertEquals(
            listOf("a", "b"),
            player.queue.value.entries.map { it.item.id.value },
            "what cannot sound must not take the place of the queue",
        )
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    private val said = mutableListOf<Problem>()

    private fun TestScope.listen(player: QueuePlayer) {
        backgroundScope.launch {
            player.state
                .map { it.problem to it.failed }
                .distinctUntilChanged()
                .collect { (problem, _) -> if (problem != null) said += problem }
        }
        runCurrent()
    }

    @Test
    fun `a second album that cannot be read says so too`() = runTest {
        val inside = FakeInside()
        val player = harness.run { player(inside = inside) }
        player.restored()
        player.play(listOf(track("old")))
        runCurrent()
        listen(player)
        for (group in listOf("x", "y")) {
            player.playAll(track(group).copy(kind = Kind.ALBUM))
            runCurrent()
            inside.end(group, Problem.OFFLINE)
            runCurrent()
        }
        assertEquals(listOf(Problem.OFFLINE, Problem.OFFLINE), said, "one answer for each tap")
    }

    @Test
    fun `play on a song that fails again says so again`() = runTest {
        val opener = FakeOpener { _, _ ->
            delay(1_000)
            Answer.Failed(Problem.OFFLINE)
        }
        val player = harness.run { player(opener = opener) }
        player.restored()
        listen(player)
        player.play(listOf(track("a")))
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(Status.PAUSED, player.state.value.status)
        player.resume()
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(2, opener.calls.value.size)
        assertEquals(listOf(Problem.OFFLINE, Problem.OFFLINE), said, "one answer for each tap")
    }
}
