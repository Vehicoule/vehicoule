package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Pin
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.makeList

class PinsTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    private suspend fun pins(universe: Universe = Universe.MUSIC) =
        env.library.pins(universe).first().map {
            when (it) {
                is Pin.OfItem -> it.item.title
                is Pin.OfList -> it.list.title
            }
        }

    @Test
    fun `items and lists stay in the order they were pinned, each in its universe`() = runBlocking {
        val song = track("a", "Song")
        val list = env.library.makeList(Universe.MUSIC, "Mix", listOf(song))
        env.library.pin(person("p", "Singer"), true)
        env.library.pinList(list, true)
        env.library.pin(song, true)
        env.library.pin(film("f", "Film"), true)
        // Again: neither twice, nor moved.
        env.library.pin(person("p", "Singer"), true)
        assertEquals(listOf("Singer", "Mix", "Song"), pins())
        assertEquals(listOf("Film"), pins(Universe.VIDEO))

        env.library.pin(song, false)
        env.library.renameList(list, "Mixes")
        assertEquals(listOf("Singer", "Mixes"), pins())
    }

    @Test
    fun `a deleted list takes its pin with it, and pinning it then is harmless`() = runBlocking {
        val list = env.library.makeList(Universe.MUSIC, "Mix")
        env.library.pinList(list, true)
        env.library.deleteList(list)
        assertEquals(emptyList(), pins())
        assertEquals(Answer.Ok(Unit), env.library.pinList(list, true))
        assertEquals(Answer.Ok(Unit), env.library.pinList(ItemId("never"), true))
        assertEquals(emptyList(), pins())
    }

    @Test
    fun `losing its folder does not lose a pin`() = runBlocking {
        env.device.put("/m", "a.mp3", Tags("Song", "Singer", "Album", durationMs = 100_000))
        env.library.addFolder("/m", "Main")
        val album =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first().single()
        env.library.pin(album, true)
        env.library.removeFolder("/m")
        assertEquals(listOf("Album"), pins())
    }

    @Test
    fun `losing its folder does not lose the lyrics that were corrected`() = runBlocking {
        env.device.put("/m", "a.mp3", Tags("Song", "Singer", "Album", durationMs = 100_000))
        env.library.addFolder("/m", "Main")
        val song =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()
        env.database.use {
            val _ = onlineQueries.putLyrics(song.id.value, null, "Mine", 0, 0, 0, 1)
        }
        env.library.removeFolder("/m")
        val kept = env.database.use { onlineQueries.lyricsOf(song.id.value).executeAsOne() }
        assertEquals("Mine", kept.plain)
    }
}
