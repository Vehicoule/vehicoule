package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.engine.SoundEvent

/** A song played alone, then play on a list it is part of. */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowTest {
    private val harness = PlaybackHarness()
    private val inside = FakeInside()
    private val sound = FakeSound(autoStart = true)
    private val album = listOf(track("x").copy(kind = Kind.ALBUM))
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private suspend fun TestScope.start(
        vararg playing: String,
        radio: Radio = FakeRadio(),
    ) {
        player = harness.run { player(sound = sound, inside = inside, radio = radio) }
        player.restored()
        if (playing.isNotEmpty()) player.play(songs(*playing))
        runCurrent()
    }

    private fun songs(vararg ids: String): List<Item> = ids.map { track(it) }

    private val shown
        get() = player.queue.value.entries.joinToString(" ") { it.item.id.value }

    private val current
        get() = player.state.value.current?.item?.id?.value

    private fun TestScope.page(vararg songs: String) {
        inside.page("x", *songs)
        runCurrent()
    }

    @Test
    fun `what comes after it follows, and once only`() = runTest {
        start("b")
        player.pause()
        player.resume(songs("a", "b", "c", "b", "d"))
        runCurrent()
        assertEquals("b c b d", shown)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(1, sound.loads.size)
        player.pause()
        player.resume(songs("a", "b", "c", "b", "d"))
        runCurrent()
        assertEquals("b c b d", shown)
    }

    @Test
    fun `it is looked for page after page`() = runTest {
        start("c")
        player.resume(album)
        page("a", "b")
        assertEquals("c", shown)
        page("c", "d")
        assertEquals("c d", shown)
        page("e")
        inside.end("x")
        runCurrent()
        assertEquals("c d e", shown)
    }

    @Test
    fun `all of them follow when it is not there`() = runTest {
        start("other")
        player.resume(album)
        page("a")
        page("b")
        assertEquals("other", shown)
        inside.end("x")
        runCurrent()
        assertEquals("other a b", shown)
    }

    @Test
    fun `what comes after its end plays`() = runTest {
        start("a")
        player.resume(album)
        sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
        runCurrent()
        assertEquals(Status.ENDED, player.state.value.status)
        page("a", "b")
        assertEquals("b", current)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `it stays out of what is played since`() = runTest {
        start("a")
        player.resume(album)
        runCurrent()
        // Both are asked for before the player had its turn.
        player.play(songs("new"))
        page("a", "b")
        inside.end("x", Problem.OFFLINE)
        runCurrent()
        assertEquals("new", shown)
        assertNull(player.state.value.problem)
        assertEquals(listOf("x"), inside.stopped)
    }

    @Test
    fun `it stays out of what was asked for just before`() = runTest {
        start("a")
        player.play(songs("new"))
        player.resume(songs("a", "b"))
        runCurrent()
        assertEquals("new", shown)
    }

    @Test
    fun `what may come before it does not follow`() = runTest {
        start("c")
        player.resume(album)
        page("a", "b")
        inside.end("x", Problem.OFFLINE)
        runCurrent()
        assertEquals("c", shown)
    }

    @Test
    fun `what was read after it stays when the rest fails, also twice the same`() = runTest {
        start("c")
        player.resume(album)
        page("c", "d")
        page("c")
        inside.end("x", Problem.OFFLINE)
        runCurrent()
        assertEquals("c d c", shown)
        assertNull(player.state.value.problem)
    }

    @Test
    fun `an album that is on its way is not there twice`() = runTest {
        start()
        player.playAll(album.single())
        page("a")
        player.pause()
        player.resume(album)
        page("b", "c")
        inside.end("x")
        runCurrent()
        assertEquals("a b c", shown)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `a radio keeps its queue`() = runTest {
        val later = CompletableDeferred<Answer<ItemList>>()
        start(radio = { _, _ -> later.await() })
        player.playRadio(track("a"))
        runCurrent()
        player.pause()
        player.resume(songs("a", "b"))
        later.complete(Answer.Ok(ItemList(songs("r", "s"))))
        runCurrent()
        assertEquals("a r s", shown)
    }

    @Test
    fun `nothing is said when what follows cannot be read`() = runTest {
        start("a")
        player.resume(album)
        inside.end("x", Problem.OFFLINE)
        runCurrent()
        assertEquals("a", shown)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertNull(player.state.value.problem)
    }
}
