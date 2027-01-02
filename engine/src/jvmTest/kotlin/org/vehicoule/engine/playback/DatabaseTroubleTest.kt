package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.whileFull
import org.vehicoule.engine.whileUnreadable

/** What is kept of the queues when the database refuses for a while. */
@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseTroubleTest {
    private val harness = PlaybackHarness()
    private val film = mediaItem("film", Kind.FILM)
    private val album = track("x").copy(kind = Kind.ALBUM)
    private val inside = FakeInside()
    private lateinit var scope: CoroutineScope
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private suspend fun TestScope.launch() {
        scope = harness.childScope(backgroundScope.coroutineContext)
        player = harness.run { player(scope = scope, inside = inside) }
        player.restored()
    }

    /** The last session comes back after what [asked] does. */
    private suspend fun TestScope.launchSlowly(asked: QueuePlayer.() -> Unit) {
        val hold = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val reading =
            backgroundScope.launch(Dispatchers.IO) {
                harness.database.read {
                    held.complete(Unit)
                    runBlocking { hold.await() }
                }
            }
        held.await()
        scope = harness.childScope(backgroundScope.coroutineContext)
        player = harness.run { player(scope = scope, inside = inside) }
        player.asked()
        runCurrent()
        shows("", null, Status.STOPPED)
        hold.complete(Unit)
        reading.join()
        player.restored()
        player.flush()
        runCurrent()
    }

    private suspend fun stop() {
        player.flush()
        scope.cancel()
        scope.coroutineContext.job.join()
    }

    private suspend fun TestScope.does(command: QueuePlayer.() -> Unit) {
        player.command()
        player.flush()
        runCurrent()
    }

    private suspend fun TestScope.play(vararg items: Item) = does { play(items.toList()) }

    private fun shows(items: String, current: String?, status: Status) {
        assertEquals(items, player.queue.value.entries.joinToString(" ") { it.item.id.value })
        assertEquals(current, player.state.value.current?.item?.id?.value)
        assertEquals(status, player.state.value.status)
    }

    @Test
    fun `a pause before the last session is back is kept for an album`() = runTest {
        launch()
        play(track("old"))
        stop()
        launchSlowly {
            playAll(album)
            pause()
            inside.page("x", "a")
        }
        shows("a", "a", Status.PAUSED)
    }

    @Test
    fun `an album is whole when the last session comes back after its first page`() = runTest {
        launch()
        play(track("old"))
        stop()
        launchSlowly {
            playAll(album)
            resume(Universe.MUSIC)
            inside.page("x", "a")
        }
        inside.page("x", "b")
        runCurrent()
        shows("a b", "a", Status.PLAYING)
    }

    @Test
    fun `what was asked before an album does not touch it while the last session comes back`() =
        runTest {
            launch()
            play(film)
            play(track("old"))
            stop()
            launchSlowly {
                pause()
                addLast(listOf(track("n")))
                resume(Universe.VIDEO)
                playAll(album)
                inside.page("x", "a")
            }
            shows("a", "a", Status.PLAYING)
        }

    @Test
    fun `an album gives way to what plays after it while the last session comes back`() = runTest {
        launch()
        play(track("old"))
        stop()
        var seen: List<String>? = null
        launchSlowly {
            playAll(album)
            addLast(listOf(track("n")))
            play(listOf(track("b")))
            inside.page("x", "a")
            // As Android asks what to resume.
            scope.launch {
                restored()
                seen = queue.value.entries.map { it.item.id.value }
            }
        }
        shows("b", "b", Status.PLAYING)
        assertEquals(listOf("b"), seen)
    }

    @Test
    fun `a film is added even if the music, added with it, cannot be`() = runTest {
        launch()
        play(film)
        harness.database.whileUnreadable {
            does { addLast(listOf(track("n"), mediaItem("other", Kind.FILM))) }
        }
        shows("film other", "film", Status.PLAYING)
    }

    @Test
    fun `a series is read even if the film added with it cannot be`() = runTest {
        launch()
        play(film)
        play(track("a"))
        val found = mutableSetOf<String>()
        for (reads in 0..12) {
            harness.database.whileUnreadable(reads) {
                does {
                    addLast(
                        listOf(
                            mediaItem("film$reads", Kind.FILM),
                            mediaItem("s$reads", Kind.SERIES),
                        ),
                    )
                }
            }
            inside.page("s$reads", "episode")
            inside.end("s$reads")
            runCurrent()
            does { resume(Universe.VIDEO) }
            val ids = player.queue.value.entries.map { it.item.id.value }
            found += (ids - "film").joinToString(" ")
            play(film)
            play(track("a"))
        }
        assertTrue("episode" in found, "$found")
        assertTrue(found.none { it.startsWith("film") && "episode" !in it }, "$found")
    }

    @Test
    fun `an older queue written late is not the one used last`() = runTest {
        launch()
        val store = SessionStore(harness.database, backgroundScope)
        fun submit(item: Item) {
            val queue = PlayQueue().replace(listOf(item), null, false, Random(1))
            store.submitSession(
                SessionSnapshot(item.universe, true, queue, 0L, false, null, null),
            )
        }
        harness.database.whileFull {
            submit(track("a"))
            store.flush()
        }
        // The music is refused once more, the film is not.
        harness.database.whileFull("DELETE FROM queue_entry", times = 1) {
            submit(film)
            store.flush()
        }
        store.flush()
        assertEquals(Universe.VIDEO, store.loadLast()?.universe)
        assertEquals("a", store.load(Universe.MUSIC)?.queue?.currentEntry?.item?.id?.value)
    }

    @Test
    fun `a queue that could not be read is not written over by a film`() = runTest {
        launch()
        play(track("a"), track("b"))
        stop()
        harness.database.whileUnreadable {
            launch()
            does { addLast(listOf(track("c"))) }
        }
        play(film)
        does { resume(Universe.MUSIC) }
        shows("a b", "a", Status.PLAYING)
        does { addLast(listOf(track("c"))) }
        stop()
        launch()
        shows("a b c", "a", Status.PAUSED)
    }

    @Test
    fun `a queue that could not be written is not lost`() = runTest {
        launch()
        play(track("old"))
        harness.database.whileFull {
            play(track("a"), track("b"))
            does { next() }
            play(film)
            does { resume(Universe.MUSIC) }
            shows("a b", "b", Status.PLAYING)
        }
        stop()
        launch()
        shows("a b", "b", Status.PAUSED)
        does { resume(Universe.VIDEO) }
        shows("film", "film", Status.PLAYING)
    }

    @Test
    fun `what is added at the end does not write the whole queue again`() = runTest {
        launch()
        play(track("a"), track("b"))
        val again =
            harness.database.whileFull("DELETE FROM queue_entry") {
                does { addLast(listOf(track("c"), track("d"))) }
                does { next() }
            }
        assertEquals(emptyList(), again)
        stop()
        launch()
        shows("a b c d", "b", Status.PAUSED)
        val moved =
            harness.database.whileFull("DELETE FROM queue_entry") {
                does { addLast(listOf(track("e"))) }
                does { move(queue.value.entries.first().id, before = null) }
            }
        assertTrue(moved.isNotEmpty())
        stop()
        launch()
        shows("b c d e a", "b", Status.PAUSED)
    }

    @Test
    fun `a song heard while the disk is full is in the history once there is room`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.restored()
        player.play(listOf(track("a"), track("b")))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }
        player.flush()

        harness.database.whileFull {
            for (i in 1..18) {
                advanceTimeBy(2_000)
                sound.emit(SoundEvent.Moved(load, 0, i * 2_000L, true))
                runCurrent()
            }
            player.next()
            player.flush()
        }
        // There is room again, and the queue is written.
        player.pause()
        player.flush()
        assertEquals("b", harness.readQueueEntries()[1].itemId)
        assertEquals(player.state.value.current?.id?.value, harness.readSession()?.entryId)

        val plays = harness.database.use { playQueries.plays().executeAsList() }
        assertEquals(listOf("a"), plays.map { it.item_id }, "36 s were heard")
    }
}
