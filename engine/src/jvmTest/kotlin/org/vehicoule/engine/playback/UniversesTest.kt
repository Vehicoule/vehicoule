package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent

/** Music, video and books each keep their queue. Only one plays. */
@OptIn(ExperimentalCoroutinesApi::class)
class UniversesTest {
    private val harness = PlaybackHarness()
    private val film = mediaItem("film", Kind.FILM)
    private lateinit var scope: CoroutineScope
    private lateinit var sound: FakeSound
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private fun TestScope.launch() {
        scope = harness.childScope(backgroundScope.coroutineContext)
        sound = FakeSound(autoStart = true)
        player = harness.run { player(sound = sound, scope = scope) }
    }

    private suspend fun TestScope.restart() {
        player.flush()
        scope.cancel()
        scope.coroutineContext.job.join()
        launch()
        player.restored()
    }

    /** Commands that read the database take their turn too. */
    private suspend fun TestScope.does(command: QueuePlayer.() -> Unit) {
        player.command()
        player.flush()
        runCurrent()
    }

    private suspend fun TestScope.play(vararg items: Item, startAt: Int? = null) = does {
        play(items.toList(), startAt)
    }

    private suspend fun TestScope.heardUntil(positionMs: Long) {
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, positionMs, true))
        player.state.first { it.clock.positionMs == positionMs }
    }

    private fun shows(items: String, current: String?, status: Status) {
        assertEquals(items, player.queue.value.entries.joinToString(" ") { it.item.id.value })
        assertEquals(current, player.state.value.current?.item?.id?.value)
        assertEquals(status, player.state.value.status)
    }

    @Test
    fun `a film keeps the music aside, and its end does not bring it back`() = runTest {
        launch()
        player.restored()
        play(track("a"), track("b"), track("c"), startAt = 1)
        does { repeat(Repeat.ALL) }
        does { shuffle(true) }
        heardUntil(42_000)
        val music = player.playQueue

        play(film)
        shows("film", "film", Status.PLAYING)
        assertEquals(Repeat.OFF, player.state.value.repeat)
        assertEquals(false, player.state.value.shuffled)
        heardUntil(50_000)
        val loads = sound.loads.size
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        runCurrent()
        shows("film", "film", Status.ENDED)
        assertEquals(loads, sound.loads.size)

        does { resume(Universe.MUSIC) }
        assertEquals(music, player.playQueue)
        assertEquals("file:///b.ogg", sound.loads.last().media.location)
        assertEquals(42_000, sound.loads.last().startMs)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `the one used last is back at start, and the others when asked`() = runTest {
        launch()
        player.restored()
        play(track("a"), track("b"))
        does { repeat(Repeat.ONE) }
        heardUntil(20_000)
        play(film)
        heardUntil(30_000)
        restart()
        shows("film", "film", Status.PAUSED)
        assertEquals(30_000, player.state.value.clock.positionMs)

        does { resume(Universe.MUSIC) }
        shows("a b", "a", Status.PLAYING)
        assertEquals(20_000, sound.loads.last().startMs)
        restart()
        shows("a b", "a", Status.PAUSED)
        // What replaces the queue of a universe repeats as the one before.
        play(film)
        assertEquals(Repeat.OFF, player.state.value.repeat)
        play(track("c"))
        shows("c", "c", Status.PLAYING)
        assertEquals(Repeat.ONE, player.state.value.repeat)
    }

    @Test
    fun `asking for a universe without a queue changes nothing`() = runTest {
        launch()
        player.restored()
        play(track("a"))
        does { resume(Universe.BOOKS) }
        shows("a", "a", Status.PLAYING)
        assertEquals(1, sound.loads.size)

        does { pause() }
        shows("a", "a", Status.PAUSED)
        does { resume(Universe.MUSIC) }
        shows("a", "a", Status.PLAYING)
        assertEquals(1, sound.loads.size)
    }

    @Test
    fun `a film that ended starts again when it is asked for`() = runTest {
        launch()
        player.restored()
        play(film)
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        player.state.first { it.status == Status.ENDED }
        play(track("a"))
        does { resume(Universe.VIDEO) }
        shows("film", "film", Status.PLAYING)
        assertEquals(0, sound.loads.last().startMs)
    }

    @Test
    fun `what is added from another universe goes to its queue in silence`() = runTest {
        launch()
        player.restored()
        play(track("a"), track("b"))
        play(film)
        val calls = sound.calls.value.size
        does { addLast(listOf(track("last"), mediaItem("sequel", Kind.FILM))) }
        does { addNext(listOf(track("next"))) }
        does { addLast(listOf(mediaItem("book", Kind.BOOK))) }
        shows("film sequel", "film", Status.PLAYING)
        val since = sound.calls.value.drop(calls)
        assertEquals(emptyList(), since.filter { it !is SoundCall.Prepare })

        does { resume(Universe.MUSIC) }
        shows("a next b last", "a", Status.PLAYING)
        does { resume(Universe.BOOKS) }
        shows("book", "book", Status.PLAYING)
    }

    @Test
    fun `what is added to a queue that ended is what it plays next`() = runTest {
        launch()
        player.restored()
        play(track("a"))
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        player.state.first { it.status == Status.ENDED }
        play(film)
        does { addLast(listOf(track("b"))) }
        does { resume(Universe.MUSIC) }
        shows("a b", "b", Status.PLAYING)
    }

    @Test
    fun `an empty queue gives way to what is added`() = runTest {
        launch()
        player.restored()
        play(film)
        play(track("a"))
        does { remove(queue.value.entries.single().id) }
        shows("", null, Status.STOPPED)
        does { addLast(listOf(mediaItem("sequel", Kind.FILM))) }
        shows("film sequel", "film", Status.PAUSED)
    }

    @Test
    fun `a film before the last session is back does not erase the music`() = runTest {
        launch()
        player.restored()
        play(track("a"))
        heardUntil(20_000)
        player.flush()
        scope.cancel()
        scope.coroutineContext.job.join()

        launch()
        player.addLast(listOf(track("b")))
        play(film)
        shows("film", "film", Status.PLAYING)
        does { resume(Universe.MUSIC) }
        shows("a b", "a", Status.PLAYING)
        assertEquals(20_000, sound.loads.last().startMs)
    }

    @Test
    fun `a queue holds one universe, that of its start`() = runTest {
        launch()
        player.restored()
        play(track("a"), film, track("b"), startAt = 2)
        shows("a b", "b", Status.PLAYING)
    }
}
