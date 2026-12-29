package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Cover
import org.vehicoule.api.FolderState
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Tags

class IdentityTest {
    private val env = LibraryFixture()
    private val device = env.device
    private val library = env.library

    @AfterTest fun clean() = env.close()

    private suspend fun tracks() =
        library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first()

    private suspend fun files() =
        env.query("SELECT location, item_id FROM file WHERE folder IS NOT NULL AND missing = 0") {
                it.getString(0)!! to it.getString(1)!!
            }
            .toMap()

    private suspend fun roots() =
        env.database.use { folderQueries.folderLocations().executeAsList() }

    @Test
    fun `adding a child scans the outer folder`() = runBlocking {
        library.addFolder("/m", "Music")
        device.put("/m", "disc/song", Tags("Song"))
        library.addFolder("/m/disc", "Disc")
        assertEquals(listOf("/m"), roots())
        assertEquals("Song", tracks().single().title)
    }

    @Test
    fun `a parent adopts both stable and changed addresses before cleaning up`() = runBlocking {
        device.put("/m/a", "song", Tags("Song"))
        device.put("/m/b", "other", Tags("Other"))
        device.put("/m/b", "gone", Tags("Gone"))
        library.addFolder("/m/a", "A")
        library.addFolder("/m/b", "B")
        val before = tracks().associateBy { it.title }
        library.like(before.getValue("Other"), true)
        device.put("/m", "a/song", Tags("Song"))
        device.put("/m", "new", Tags("Other"))
        library.addFolder("/m", "Music")
        assertEquals(listOf("/m"), roots())
        assertEquals(before - "Gone", tracks().associateBy { it.title })
        assertEquals(before.getValue("Other").id.value, files()["/m/new"])
    }

    @Test
    fun `an unreadable parent never replaces a child`() = runBlocking {
        device.put("/m/a", "song", Tags("Original"))
        library.addFolder("/m/a", "A")
        val before = files()
        device.put("/m", "a/song", Tags("New"), bytes = 2)
        device.lost += "/m"
        library.addFolder("/m", "M")
        assertEquals(listOf("/m/a"), roots())
        device.lost.clear()
        device.failed["/m"] = IllegalStateException()
        library.addFolder("/m", "M")
        assertEquals(listOf("/m/a"), roots())
        device.failed.clear()
        device.incomplete += "/m"
        library.addFolder("/m", "M")
        assertEquals(listOf("/m/a"), roots())
        device.incomplete.clear()
        device.onCover = { throw FolderLost() }
        library.addFolder("/m", "M")
        assertEquals(listOf("/m/a"), roots())
        assertEquals(before, files())
    }

    @Test
    fun `a folder that comes back finds its liked songs, saved again like the others`() =
        runBlocking {
            device.put("/m", "song", Tags("Song"))
            device.put("/m", "plain", Tags("Plain"))
            library.addFolder("/m", "M")
            val song = tracks().single { it.title == "Song" }
            library.like(song, true)
            library.removeFolder("/m")
            assertEquals(
                listOf(song.id.value),
                env.query("SELECT item_id FROM file WHERE folder IS NULL") { it.getString(0)!! },
            )
            assertTrue(files().isEmpty())
            library.marks.await { song.id in it.unavailable }
            library.addFolder("/m", "M")
            assertEquals(song.id.value, files()["/m/song"])
            assertEquals(setOf("Plain", "Song"), tracks().map { it.title }.toSet())
            library.marks.await {
                song.id !in it.unavailable && song.id in it.liked && song.id in it.saved
            }

            // The same after a move while the folder was away.
            library.removeFolder("/m")
            device.remove("/m", "song")
            device.put("/m", "elsewhere", Tags("Song"))
            library.addFolder("/m", "M")
            assertEquals(song.id.value, files()["/m/elsewhere"])
            library.marks.await { song.id in it.liked && song.id in it.saved }
            Unit
        }

    @Test
    fun `a move to the first folder uses only complete listings`() = runBlocking {
        library.addFolder("/a", "A")
        for (root in listOf("b", "c", "d")) {
            device.put("/$root", "song", Tags(root))
            library.addFolder("/$root", root)
        }
        val before = files()
        for (root in listOf("b", "c", "d")) device.move("/$root", "song", "/a", root)
        device.lost += "/c"
        device.incomplete += "/d"
        library.scan()
        val after = files()
        assertEquals(before["/b/song"], after["/a/b"])
        assertNotEquals(before["/c/song"], after["/a/c"])
        assertNotEquals(before["/d/song"], after["/a/d"])
    }

    private suspend fun swap(interrupt: suspend () -> Unit) {
        repeat(65) { device.put("/m", "$it", Tags("Song $it")) }
        library.addFolder("/m", "M")
        val before = files()
        repeat(65) {
            val song =
                when (it) {
                    0 -> 64
                    64 -> 0
                    else -> it
                }
            device.put("/m", "$it", Tags("Song $song"), modifiedAtMs = 2)
        }
        interrupt()
        library.scan()
        assertEquals(
            before + mapOf("/m/0" to before.getValue("/m/64"), "/m/64" to before.getValue("/m/0")),
            files(),
        )
        assertEquals(65, tracks().size)
    }

    @Test
    fun `a swap survives an aborted second batch`() = runBlocking {
        swap {
            env.exec(
                "CREATE TRIGGER full BEFORE INSERT ON file WHEN NEW.location='/m/64' BEGIN SELECT RAISE(ABORT,'full'); END",
            )
            library.scan()
            env.exec("DROP TRIGGER full")
        }
    }

    @Test
    fun `a swap survives cancellation between batches`() = runBlocking {
        swap {
            device.onTags = { file, _ -> if (file.name == "64") throw CancellationException() }
            library.scan()
            device.onTags = null
        }
    }

    @Test
    fun `a move prefers the closest title and artist over duration`() = runBlocking {
        device.put("/m", "a", Tags("Other", durationMs = 10000))
        device.put("/m", "b", Tags("Song", "Ana", durationMs = 11000))
        device.put("/m", "c", Tags("Song", "Ana", durationMs = 10100))
        library.addFolder("/m", "M")
        val wanted = files()["/m/c"]
        device.clearFolder("/m")
        device.put("/m", "new", Tags("Song", "ANA", durationMs = 10000))
        library.scan()
        assertEquals(wanted, files()["/m/new"])
    }

    @Test
    fun `an ambiguous duration never transfers a like`() = runBlocking {
        device.put("/m", "a", Tags("One", durationMs = 10000))
        device.put("/m", "b", Tags("Two", durationMs = 10000))
        library.addFolder("/m", "M")
        val before = files().values
        device.clearFolder("/m")
        device.put("/m", "new", Tags("Three", durationMs = 10000))
        library.scan()
        assertTrue(files().getValue("/m/new") !in before)
    }

    @Test
    fun `lost access during tags or cover keeps the old file`() = runBlocking {
        device.put("/m", "song", Tags("Song"))
        library.addFolder("/m", "M")
        val before = files()
        device.put("/m", "song", Tags("Other"), bytes = 2)
        device.onTags = { _, _ -> throw FolderLost() }
        library.scan()
        suspend fun checkLost() {
            assertEquals(
                "access_lost",
                env.database.use { folderQueries.folderProblem("/m").executeAsOne().problem },
            )
            library.folders.await { it.singleOrNull()?.state == FolderState.ACCESS_LOST }
            assertEquals(before, files())
        }
        checkLost()
        device.onTags = null
        device.onCover = { throw FolderLost() }
        library.scan()
        checkLost()
    }

    @Test
    fun `errors reading known files leave the description and stamp for a retry`() = runBlocking {
        device.put("/m", "a", Tags("A"))
        device.put("/m", "b", Tags("B"))
        library.addFolder("/m", "M")
        val before = tracks()
        device.put("/m", "a", Tags("New A"), bytes = 2, modifiedAtMs = 3)
        device.put("/m", "b", Tags("New B"), bytes = 2, modifiedAtMs = 3)
        device.onTags = { file, _ -> if (file.name == "a") error("tags") }
        device.onCover = { if (it.name == "b") error("cover") }
        library.scan()
        assertEquals(before, tracks())
        assertEquals(
            2L,
            env.query("SELECT count(*) FROM file WHERE bytes=1000 AND modified_at_ms=1000") {
                    it.getLong(0)
                }
                .single(),
        )
        device.onTags = null
        device.onCover = null
        device.tagCalls.set(0)
        library.scan()
        assertEquals(2, device.tagCalls.get())
    }

    @Test
    fun `a track keeps its picture when moving to an album without one`() = runBlocking {
        val cover = Cover("cover:song")
        device.put("/m", "a", Tags("Song"), cover = cover)
        library.addFolder("/m", "M")
        device.move("/m", "a", "/m", "b", Tags("Song", album = "New"), keepCover = false)
        library.scan()
        assertEquals(cover, tracks().single().cover)
    }

    @Test
    fun `a failed independent batch cannot strand a move in another folder`() = runBlocking {
        library.addFolder("/a", "A")
        device.put("/b", "old", Tags("Original"))
        library.addFolder("/b", "B")
        val id = files()["/b/old"]
        device.move("/b", "old", "/a", "new")
        device.put("/b", "fresh", Tags("Fresh"), bytes = 2)
        env.exec(
            "CREATE TRIGGER full BEFORE INSERT ON file WHEN NEW.location='/b/fresh' BEGIN SELECT RAISE(ABORT,'full'); END",
        )
        library.scan()
        env.exec("DROP TRIGGER full")
        library.scan()
        assertEquals(id, files()["/a/new"])
    }
}
