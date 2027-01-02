package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent

/** Albums and playlists, played or added while a plugin still tells what they hold. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupsTest {
    private val harness = PlaybackHarness()
    private val inside = FakeInside()
    private val sound = FakeSound(autoStart = true)
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private fun album(id: String) = track(id).copy(kind = Kind.ALBUM)

    private suspend fun TestScope.start(vararg playing: String) {
        player = harness.run { player(sound = sound, inside = inside) }
        player.restored()
        if (playing.isNotEmpty()) player.play(playing.map { track(it) })
        runCurrent()
    }

    private val shown
        get() = player.queue.value.entries.joinToString(" ") { it.item.id.value }

    private val current
        get() = player.state.value.current?.item?.id?.value

    private fun TestScope.page(group: String, vararg songs: String) {
        inside.page(group, *songs)
        runCurrent()
    }

    private fun TestScope.end(group: String, problem: Problem? = null) {
        inside.end(group, problem)
        runCurrent()
    }

    @Test
    fun `an album plays from its first page, and the next ones follow`() = runTest {
        start("old")
        player.playAll(album("x"))
        runCurrent()
        assertEquals("old", current)
        page("x", "a", "b")
        assertEquals("a b", shown)
        assertEquals(Status.PLAYING, player.state.value.status)
        val before = sound.loads.size
        player.next()
        page("x", "c")
        page("x", "d")
        end("x")
        assertEquals("a b c d", shown)
        assertEquals("b", current)
        assertEquals(before, sound.loads.size)
        assertEquals(1, sound.calls.value.count { it is SoundCall.Skip })
        assertNull(player.state.value.problem)
    }

    @Test
    fun `a start further away waits for its page`() = runTest {
        start("old")
        player.playAll(album("x"), startAt = ItemId("c"))
        page("x", "a", "b")
        assertEquals("old", shown)
        page("x", "c", "d")
        assertEquals("a b c d", shown)
        assertEquals("c", current)
        page("x", "e")
        assertEquals("a b c d e", shown)
    }

    @Test
    fun `shuffled, everything is there before it starts`() = runTest {
        start("old")
        val starts =
            List(20) { n ->
                player.playAll(album("x$n"), shuffled = true)
                page("x$n", "a", "b")
                page("x$n", "c", "d")
                if (n == 0) assertEquals("old", shown)
                end("x$n")
                val order =
                    player.playQueue.original.orEmpty().joinToString(" ") { it.item.id.value }
                assertEquals("a b c d", order)
                current
            }
        assertEquals(4, starts.toSet().size)
        player.playAll(album("y"), startAt = ItemId("c"), shuffled = true)
        page("y", "a", "b", "c")
        end("y")
        assertEquals("c", current)
    }

    @Test
    fun `pages that come after a shuffle keep the order without it`() = runTest {
        start()
        player.playAll(album("x"))
        page("x", "a", "b", "c")
        player.shuffle(true)
        page("x", "d", "e")
        player.shuffle(false)
        runCurrent()
        assertEquals("a b c d e", shown)
    }

    @Test
    fun `playing something else stops the reading`() = runTest {
        harness.ensureSchema()
        start()
        val others =
            listOf<Pair<String, () -> Unit>>(
                "o" to { player.play(listOf(track("o"))) },
                "o" to { player.playRadio(track("o")) },
                "o p" to
                    {
                        player.playAll(album("other"))
                        inside.page("other", "o", "p")
                    },
            )
        for ((i, other) in others.withIndex()) {
            player.playAll(album("x$i"))
            page("x$i", "a", "b")
            other.second()
            runCurrent()
            page("x$i", "c")
            assertEquals(other.first, shown)
            assertEquals("x$i", inside.stopped.last())
        }
    }

    @Test
    fun `a page that fails keeps what is there and says why`() = runTest {
        start()
        player.playAll(album("x"))
        page("x", "a", "b")
        end("x", Problem.OFFLINE)
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 1_000, true))
        runCurrent()
        assertEquals("a b", shown)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(Problem.OFFLINE, player.state.value.problem)
        assertNull(player.state.value.failed)

        // Shuffled, it waited for all of it.
        player.playAll(album("y"), shuffled = true)
        page("y", "c")
        end("y", Problem.PLUGIN_FAILED)
        assertEquals("c", shown)
        assertEquals(Problem.PLUGIN_FAILED, player.state.value.problem)
    }

    @Test
    fun `an album without anything says so, and what plays goes on`() = runTest {
        start("old")
        for ((group, problem) in listOf("x" to null, "y" to Problem.OFFLINE)) {
            player.playAll(album(group))
            end(group, problem)
            assertEquals("old", shown)
            assertEquals(Status.PLAYING, player.state.value.status)
            assertEquals(problem ?: Problem.NOT_FOUND, player.state.value.problem)
            assertNull(player.state.value.failed)
        }
    }

    @Test
    fun `a pause before the first page is kept`() = runTest {
        start("old")
        player.playAll(album("x"))
        player.pause()
        page("x", "a")
        assertEquals("a", current)
        assertEquals(Status.PAUSED, player.state.value.status)
        player.resume()
        runCurrent()
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `going on with what was paused before gives the album up`() = runTest {
        start("old")
        val ways = mapOf("x" to { player.resume() }, "y" to { player.resume(Universe.MUSIC) })
        for ((name, resume) in ways) {
            player.pause()
            player.playAll(album(name))
            runCurrent()
            player.addLast(listOf(track("more")))
            resume()
            runCurrent()
            assertEquals(Status.PLAYING, player.state.value.status)
            page(name, "a", "b")
            assertEquals("old", current)
            assertEquals(Status.PLAYING, player.state.value.status)
        }
        assertEquals("old more more", shown)
        assertEquals(listOf("x", "y"), inside.stopped)
    }

    @Test
    fun `a pause and a resume while the album loads are for the album`() = runTest {
        start("old")
        for (pausedBefore in listOf(false, true)) {
            if (pausedBefore) player.pause()
            player.playAll(album("x$pausedBefore"))
            player.pause()
            player.resume()
            runCurrent()
            // The system takes the sound, and the user wants it back.
            sound.emit(SoundEvent.Moved(sound.loads.last().load, 0L, 0L, playing = false))
            runCurrent()
            player.resume()
            page("x$pausedBefore", "a$pausedBefore")
            assertEquals("a$pausedBefore", current)
            assertEquals(Status.PLAYING, player.state.value.status)
        }
    }

    @Test
    fun `an album that plays is read to its end after a pause of the system`() = runTest {
        start("old")
        player.pause()
        player.playAll(album("x"))
        page("x", "a")
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0L, 0L, playing = false))
        runCurrent()
        assertEquals(Status.PAUSED, player.state.value.status)
        player.resume()
        page("x", "b")
        assertEquals("a b", shown)
    }

    @Test
    fun `without anything to go on with, the album still comes`() = runTest {
        start()
        player.playAll(album("x"))
        player.resume()
        page("x", "a")
        assertEquals("a", current)
    }

    @Test
    fun `what is added before the first page joins the album`() = runTest {
        start("old")
        player.playAll(album("x"))
        player.addNext(listOf(track("n")))
        player.addLast(listOf(track("l")))
        page("x", "a", "b")
        end("x")
        assertEquals("a n b l", shown)
        assertEquals("a", current)
    }

    @Test
    fun `what is added stays with the old queue when the album cannot be read`() = runTest {
        start("old")
        player.playAll(album("x"))
        player.addLast(listOf(track("l")))
        runCurrent()
        end("x", Problem.OFFLINE)
        assertEquals("old l", shown)
        assertEquals("old", current)
    }

    @Test
    fun `what is added to the music is there after a film that came before the album`() = runTest {
        start("old")
        player.playAll(album("x"))
        player.addLast(listOf(track("l")))
        player.play(listOf(mediaItem("film", Kind.FILM)))
        runCurrent()
        assertEquals("film", shown)
        player.resume(Universe.MUSIC)
        player.queue.first { it.entries.size == 2 }
        assertEquals("old l", shown)
    }

    @Test
    fun `what is added to the music is there when it comes back before the album`() = runTest {
        start("old")
        player.play(listOf(mediaItem("film", Kind.FILM)))
        player.playAll(album("x"))
        player.addLast(listOf(track("l")))
        player.resume(Universe.MUSIC)
        player.flush()
        runCurrent()
        assertEquals("old l", shown)
        page("x", "a")
        assertEquals("old l", shown)
    }

    private fun TestScope.ends() {
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        runCurrent()
    }

    @Test
    fun `the music goes on when a page comes after the end`() = runTest {
        start()
        player.playAll(album("x"))
        page("x", "a")
        ends()
        assertEquals(Status.ENDED, player.state.value.status)
        page("x", "b", "c")
        assertEquals("a b c", shown)
        assertEquals("b", current)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `a page that comes after the end stays silent once the user stopped`() = runTest {
        start()
        player.playAll(album("x"))
        page("x", "a")
        ends()
        player.stop()
        page("x", "b")
        assertEquals("a b", shown)
        assertEquals(1, sound.loads.size)
    }

    @Test
    fun `an album that is added keeps its place while the user adds more`() = runTest {
        start("a", "b")
        player.addNext(listOf(album("x")))
        player.addLast(listOf(album("y"), track("t"), album("z")))
        player.addNext(listOf(track("n")))
        player.addLast(listOf(track("l")))
        runCurrent()
        assertEquals("a n b l", shown)
        page("y", "y1")
        page("x", "x1", "x2")
        page("y", "y2")
        end("y")
        page("x", "x3")
        end("x")
        page("z", "z1")
        end("z")
        assertEquals("a n x1 x2 x3 b y1 y2 t z1 l", shown)
        assertEquals("a", current)
        assertNull(player.state.value.problem)
    }

    @Test
    fun `the order of two albums does not depend on which one is read first`() = runTest {
        for (first in listOf("x", "y")) {
            harness.ensureSchema()
            start("a", "b")
            val second = if (first == "x") "y" else "x"
            val run = first + "0"
            for ((next, wanted) in listOf(true to "a y1 x1 b", false to "a b x1 y1")) {
                player.play(listOf(track("a"), track("b")))
                for (id in listOf("x", "y")) {
                    val group = listOf(album("$id$run$next"))
                    if (next) player.addNext(group) else player.addLast(group)
                }
                runCurrent()
                for (id in listOf(first, second)) {
                    page("$id$run$next", "${id}1")
                    end("$id$run$next")
                }
                assertEquals(wanted, shown)
            }
        }
    }

    @Test
    fun `an album that is added stays right when the user acts meanwhile`() = runTest {
        start("a", "b", "c", "d")
        player.addNext(listOf(album("x")))
        // Behind what plays, it would never be heard.
        player.next()
        page("x", "x1")
        assertEquals("a b x1 c d", shown)
        // Moved, removed, shuffled and back.
        player.move(player.queue.value.entries.first().id, before = null)
        player.shuffle(true)
        player.remove(player.queue.value.entries.first { it.item.id.value == "c" }.id)
        player.shuffle(false)
        page("x", "x2")
        end("x")
        assertEquals("b x1 x2 d a", shown)
        assertEquals("b", current)
    }

    @Test
    fun `an album added while shuffled is in its order without shuffle`() = runTest {
        start("a", "b", "c")
        player.shuffle(true)
        player.addNext(listOf(album("x")))
        page("x", "x1", "x2")
        end("x")
        assertEquals("a x1 x2", shown.substringBeforeLast(" ").substringBeforeLast(" "))
        player.shuffle(false)
        runCurrent()
        assertEquals("a x1 x2 b c", shown)
    }

    @Test
    fun `an album that cannot be read says so, and the rest is added`() = runTest {
        start("a")
        player.addLast(listOf(album("x"), track("t")))
        page("x", "x1")
        end("x", Problem.OFFLINE)
        assertEquals("a x1 t", shown)
        assertEquals(Problem.OFFLINE, player.state.value.problem)
        assertNull(player.state.value.failed)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `an album added to a queue that is replaced goes with it`() = runTest {
        start("a")
        player.addLast(listOf(album("x")))
        runCurrent()
        player.play(listOf(track("b")))
        page("x", "x1")
        assertEquals("b", shown)
        assertEquals(listOf("x"), inside.stopped)
    }

    @Test
    fun `an album added to an empty queue waits for the user`() = runTest {
        start()
        player.addNext(listOf(album("x")))
        page("x", "x1", "x2")
        end("x")
        assertEquals("x1 x2", shown)
        assertEquals("x1", current)
        assertEquals(Status.PAUSED, player.state.value.status)
        assertEquals(emptyList(), sound.loads)
    }

    @Test
    fun `an album goes to the music set aside while a film plays`() = runTest {
        start("a", "b")
        player.repeat(Repeat.ALL)
        player.addNext(listOf(album("x")))
        player.play(listOf(mediaItem("film", Kind.FILM)))
        page("x", "x1")
        end("x")
        player.flush()
        assertEquals("film", shown)
        player.resume(Universe.MUSIC)
        player.queue.first { it.entries.size == 3 }
        assertEquals("a x1 b", shown)
        assertEquals("a", current)
        assertEquals(Repeat.ALL, player.state.value.repeat)
    }
}

/** Its pages come when the test says so. */
internal class FakeInside : Inside {
    private val pages = HashMap<String, Channel<List<Item>>>()
    private val problems = HashMap<String, Problem?>()
    val stopped = mutableListOf<String>()

    private fun of(group: String) = pages.getOrPut(group) { Channel(Channel.UNLIMITED) }

    fun page(group: String, vararg songs: String) {
        check(of(group).trySend(songs.map { track(it) }).isSuccess)
    }

    fun end(group: String, problem: Problem? = null) {
        problems[group] = problem
        of(group).close()
    }

    override suspend fun read(group: Item, onPage: suspend (List<Item>) -> Unit): Problem? {
        try {
            for (page in of(group.id.value)) onPage(page)
        } catch (e: CancellationException) {
            stopped += group.id.value
            throw e
        }
        return problems[group.id.value]
    }
}
