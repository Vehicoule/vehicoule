package org.vehicoule.desktop

import dev.nucleusframework.media.control.MediaControlEvent
import dev.nucleusframework.media.control.MediaMetadata
import dev.nucleusframework.media.control.MediaPlaybackState
import dev.nucleusframework.media.control.MediaPlaybackStatus
import java.io.File
import java.lang.reflect.Proxy
import java.net.URI
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.skia.EncodedImageFormat
import org.vehicoule.api.Answer
import org.vehicoule.api.Clock
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

class NowPlayingTest {
    private val folder = createTempDirectory("now-playing").toFile()

    init {
        File(folder, "of the last time").writeText("")
    }

    private val state = MutableStateFlow(PlayerState())
    private val asked = mutableListOf<String>()
    private val covers = mutableMapOf<String, CompletableDeferred<ByteArray?>>()

    /** Writes down what is asked of it. */
    private val player =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, call, with
            ->
            if (call.name == "getState") return@newProxyInstance state
            asked += call.name + with.orEmpty().joinToString(", ", "(", ")")
            Unit
        } as Player

    private class Card : SystemCard {
        var pressed: (MediaControlEvent) -> Unit = {}
        var song: MediaMetadata? = null
        var at: MediaPlaybackState? = null
        var cleared = 0
        var moves = 0
        var isClosed = false

        override fun listen(pressed: (MediaControlEvent) -> Unit) {
            this.pressed = pressed
        }

        override fun show(song: MediaMetadata) {
            this.song = song
            at = null
        }

        override fun move(to: MediaPlaybackState) {
            moves++
            at = to
        }

        override fun clear() {
            cleared++
            song = null
            at = null
        }

        override fun close() {
            pressed = { error("closed") }
            isClosed = true
        }
    }

    private val card = Card()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private fun song(name: String, cover: String? = null) =
        Entry(
            EntryId(name),
            Item(
                ItemId(name),
                Universe.MUSIC,
                Kind.TRACK,
                name,
                creators = listOf(Creator("One"), Creator("Two")),
                durationMs = 180_000,
                cover = cover?.let { Cover(it) },
            ),
        )

    private fun test(block: suspend () -> Unit) = runBlocking {
        val playing = NowPlaying(player, ::cover, folder, card)
        val job = launch { playing.run() }
        withTimeout(10_000) { block() }
        job.cancelAndJoin()
        assertNull(card.song)
        assertTrue(card.isClosed)
        assertEquals(emptyList(), folder.list().orEmpty().toList(), "files left behind")
    }

    private suspend fun cover(address: String): Answer<ByteArray> =
        covers.getValue(address).await()?.let { Answer.Ok(it) } ?: Answer.Failed(Problem.OFFLINE)

    private suspend fun until(seen: () -> Boolean) {
        while (!seen()) yield()
    }

    private fun picture(color: Int) = makeImageBytes(8, 8, EncodedImageFormat.PNG, color)

    private fun coverFile() = File(URI(assertNotNull(card.song?.coverUrl)))

    @Test
    fun theSongAndItsPlaceAreShown() = test {
        state.value = PlayerState(song("A"), Status.PLAYING, Clock(42_000))
        until { card.at != null }
        assertEquals(MediaMetadata("A", "One, Two", null, null, 180_000), card.song)
        assertEquals(MediaPlaybackState(MediaPlaybackStatus.PLAYING, 42_000), card.at)

        state.value = PlayerState(song("A"), Status.PAUSED, Clock(50_000))
        until { card.at?.positionMs == 50_000L }
        assertEquals(MediaPlaybackStatus.PAUSED, card.at?.status)

        // Nothing was shown at the start: another app may be.
        assertEquals(0, card.cleared)
        state.value = PlayerState()
        until { card.song == null }
        assertEquals(1, card.cleared)
    }

    @Test
    fun whileItLoadsTheSystemDoesNotCountAlone() = test {
        state.value = PlayerState(song("A"), Status.LOADING, Clock(42_000))
        until { card.moves >= 2 }
        assertEquals(MediaPlaybackState(MediaPlaybackStatus.PLAYING, 42_000), card.at)
    }

    @Test
    fun aCoverComesAfterItsSongAndNeverWithAnother() = test {
        for (name in listOf("a", "b")) covers[name] = CompletableDeferred()
        state.value = PlayerState(song("A", "a"), Status.PLAYING)
        until { card.at != null }
        assertNull(card.song?.coverUrl)
        // Still on its way when the next one starts.
        state.value = PlayerState(song("B", "b"), Status.PLAYING)
        until { card.song?.title == "B" }
        covers.getValue("a").complete(picture(1))
        val second = picture(0xFF00FF00.toInt())
        covers.getValue("b").complete(second)
        until { card.song?.coverUrl != null }
        assertEquals("B", card.song?.title)
        assertContentEquals(second, coverFile().readBytes())
        assertEquals(1, folder.list()?.size, "files left behind")
        assertNotNull(card.at, "its place is forgotten")

        // Its real length: the picture stays.
        state.value = state.value.copy(durationMs = 181_000)
        until { card.song?.duration == 181_000L }
        assertNotNull(card.song?.coverUrl)

        state.value = PlayerState(song("C"), Status.PLAYING)
        until { card.song?.title == "C" && card.at != null }
        assertNull(card.song?.coverUrl)
        until { folder.list()?.size == 0 }
    }

    @Test
    fun twoSongsThatLookTheSameHaveTheirOwnCovers() = test {
        var last: String? = null
        for (name in listOf("a", "b")) {
            val picture = picture(name.hashCode())
            covers[name] = CompletableDeferred(picture)
            state.value = PlayerState(song("Same", name), Status.PLAYING)
            until { card.song?.coverUrl.let { it != null && it != last } }
            last = card.song?.coverUrl
            assertContentEquals(picture, coverFile().readBytes())
        }
    }

    @Test
    fun whatIsNotAPictureIsNotGivenToTheSystem() = test {
        covers["a"] = CompletableDeferred("<html>".encodeToByteArray())
        state.value = PlayerState(song("A", "a"), Status.PLAYING)
        until { covers.getValue("a").isCompleted && card.at != null }
        delay(200)
        assertNull(card.song?.coverUrl)
    }

    @Test
    fun withoutItsCoverTheSongIsStillShown() = test {
        covers["a"] = CompletableDeferred(null)
        state.value = PlayerState(song("A", "a"), Status.PLAYING)
        until { card.at != null }
        repeat(20) { yield() }
        assertEquals("A", card.song?.title)
        assertNull(card.song?.coverUrl)
    }

    @Test
    fun theKeysReachThePlayer() = test {
        state.value = PlayerState(song("A"), Status.PLAYING)
        until { card.at != null }
        card.pressed(MediaControlEvent.Toggle)
        state.value = PlayerState(song("A"), Status.PAUSED)
        for (event in
            listOf(
                MediaControlEvent.Toggle,
                MediaControlEvent.Play,
                MediaControlEvent.Pause,
                MediaControlEvent.Next,
                MediaControlEvent.Previous,
                MediaControlEvent.Stop,
                MediaControlEvent.SetPosition(61_500),
            )) card.pressed(event)
        assertEquals(
            listOf(
                "pause()",
                "resume()",
                "resume()",
                "pause()",
                "next()",
                "previous()",
                "stop()",
                "seek(61500)",
            ),
            asked,
        )
    }
}
