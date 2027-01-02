package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Codes
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.downloads.want
import org.vehicoule.engine.library.readMarks

class MergeTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()
    private val database = Database(File(folder, "library.db").path)
    private val old = Item(ItemId("old"), Universe.MUSIC, Kind.TRACK, "Lumière")
    private val new = Item(ItemId("new"), Universe.MUSIC, Kind.TRACK, "Lumiere")

    @AfterTest
    fun clean() {
        runBlocking { database.close() }
        folder.deleteRecursively()
    }

    private fun test(block: Tables.() -> Unit) = runBlocking { database.use(block) }

    private fun Tables.join() = assertTrue(merge(keep(old), keep(new)))

    @Test
    fun `the oldest mark stays, whoever has it`() = test {
        keep(old)
        keep(new)
        libraryQueries.markLiked("old", 5)
        libraryQueries.markSaved("old", 9)
        libraryQueries.markSaved("new", 7)
        libraryQueries.markFinished("new", 3)
        join()
        assertEquals(7, libraryQueries.saved("music", 1, emptyList()).executeAsOne().added_at_ms)
        assertEquals(5, libraryQueries.liked("music", 1, emptyList()).executeAsOne().added_at_ms)
        assertEquals(setOf(new.id), readMarks().finished)
    }

    @Test
    fun `plays, places in lists and progress follow`() = test {
        keep(old)
        keep(new)
        listsQueries.insertList("list", "music", "Mine", 1, 1)
        listsQueries.insertEntry("e1", "list", "old", 0, 1)
        listsQueries.insertEntry("e2", "list", "new", 1, 1)
        recordPlay(ItemId("old"), 10, 1)
        recordPlay(ItemId("new"), 20, 1)
        // The same moment twice is one play.
        recordPlay(ItemId("new"), 10, 1)
        sessionQueries.saveProgress("old", 500, 0.5, updatedAtMs = 30)
        sessionQueries.saveProgress("new", 100, 0.1, updatedAtMs = 20)
        join()
        assertEquals(
            listOf("e1" to "new", "e2" to "new"),
            listsQueries.entriesOf("list").executeAsList().map { it.id to it.item_id },
        )
        assertEquals(
            listOf(20L, 10L),
            playQueries.plays().executeAsList().map { it.started_at_ms },
        )
        assertEquals(0.5, libraryQueries.activeProgress().executeAsOne().fraction)
    }

    @Test
    fun `a pin follows, and two become one`() = test {
        keep(old)
        keep(new)
        listsQueries.pinItem("old")
        join()
        assertEquals(listOf<String?>("new"), pinned())
        val again = keep(old.copy(id = ItemId("again")))
        listsQueries.pinItem("again")
        assertTrue(merge(again, new.id))
        assertEquals(listOf<String?>("new"), pinned())
    }

    private fun Tables.pinned() =
        listsQueries.pinsInUniverse("music").executeAsList().map { it.item_id }

    @Test
    fun `the old ID leads to the new item, even through another`() = test {
        join()
        assertEquals(new.id, known(old))
        assertEquals(new.id, keep(old))
        val last = Item(ItemId("last"), Universe.MUSIC, Kind.TRACK, "Lumière")
        assertTrue(merge(new.id, keep(last)))
        assertEquals(last.id, known(old))
        assertEquals(1, itemQueries.titles().executeAsList().size)
    }

    @Test
    fun `where the old one opened, the new one opens`() = test {
        val source = Source("north", "t1")
        val found = old.copy(id = itemId(source), source = source)
        assertTrue(merge(keep(found), keep(new)))
        assertEquals(new.id, keep(found))
        assertEquals("t1", sourceQueries.of("new").executeAsOne().external_id)
    }

    @Test
    fun `one with a download does not move`() {
        test {
            keep(old)
            keep(new)
        }
        SqliteDriver(File(folder, "library.db").path) {}
            .use { it.execute(null, "INSERT INTO download VALUES ('old', 'done', NULL, 1)", 0) }
        test {
            assertFalse(merge(old.id, new.id))
            assertEquals(old.id, known(old))
            // The other way round nothing is in the way.
            assertTrue(merge(new.id, old.id))
        }
    }

    @Test
    fun `what was downloaded with the old one comes after what the new one has`() = test {
        fun playlist(id: String) = Item(ItemId(id), Universe.MUSIC, Kind.PLAYLIST, "Bay")
        val songs = listOf("wave", "reed", "float").map { old.copy(id = ItemId(it), title = it) }
        want(playlist("old"), listOf(songs[0], songs[2], songs[1]), now = 1)
        want(playlist("new"), listOf(songs[1], songs[0]), now = 1)
        assertTrue(merge(old.id, new.id))
        assertEquals(
            listOf("reed", "wave", "float"),
            libraryQueries.downloadedWith("new").executeAsList(),
        )
    }

    @Test
    fun `a downloaded album keeps its song from a folder under its new name`() = test {
        val album = Item(ItemId("a"), Universe.MUSIC, Kind.ALBUM, "Bay")
        want(album, listOf(old), now = 1)
        keep(new)
        assertTrue(merge(old.id, new.id))
        assertEquals(listOf(new.id.value), libraryQueries.downloadedWith("a").executeAsList())
    }

    @Test
    fun `two items found in the same place both open there, and it leads to the first`() = test {
        val source = Source("north", "t1")
        val first = keep(new.copy(id = itemId(source), source = source))
        keep(old)
        sourceQueries.put("north", "t1", "old", "match")
        assertEquals(listOf("t1"), sourceQueries.of("old").executeAsList().map { it.external_id })
        assertEquals(first.value, sourceQueries.itemOf("north", "t1").executeAsOne())
    }

    @Test
    fun `public codes that the new item lacks follow from the old one`() = test {
        val coded = old.copy(codes = Codes(isrc = "USRC17607839", upc = "12345"))
        val kept = new.copy(codes = Codes(upc = "99999"))
        keep(coded)
        keep(kept)
        assertTrue(merge(coded.id, kept.id))
        val merged = items(listOf(kept.id)).single()
        assertEquals("USRC17607839", merged.codes.isrc)
        assertEquals("99999", merged.codes.upc)
    }
}
