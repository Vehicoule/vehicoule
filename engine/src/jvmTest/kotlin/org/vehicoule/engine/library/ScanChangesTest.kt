package org.vehicoule.engine.library

import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Cover
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags

class ScanChangesTest {
    private val env = LibraryFixture()
    private val device = env.device
    private val library = env.library

    @AfterTest fun clean() = env.close()

    private suspend fun saved(kind: Kind = Kind.TRACK) =
        library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(kind)).first()

    private suspend fun files() =
        env.query("SELECT location, item_id FROM file WHERE folder IS NOT NULL AND missing = 0") {
                it.getString(0)!! to it.getString(1)!!
            }
            .toMap()

    @Test
    fun `two songs of the same length that swap names keep their identity`() = runBlocking {
        device.put("/m", "1", Tags("A", artist = "X", durationMs = 180_000), 10, 10)
        device.put("/m", "2", Tags("B", artist = "Y", durationMs = 180_000), 20, 20)
        library.addFolder("/m", "M")
        val before = files()
        device.move("/m", "1", toPath = "t")
        device.move("/m", "2", toPath = "1")
        device.move("/m", "t", toPath = "2")
        library.scan()
        val after = files()
        assertEquals(before["/m/1"] to before["/m/2"], after["/m/2"] to after["/m/1"])
    }

    @Test
    fun `a song moved while the folders are listed keeps its identity`() = runBlocking {
        device.put("/a", "song", Tags("Song", artist = "X", durationMs = 180_000), 10, 10)
        library.addFolder("/a", "A")
        library.addFolder("/b", "B")
        val before = files().getValue("/a/song")
        val moved = CompletableDeferred<Unit>()
        val again = CompletableDeferred<Unit>()
        device.onList = { folder ->
            if (folder == "/b" && !moved.isCompleted) {
                moved.complete(Unit)
                device.move("/a", "song", "/b", "song")
                again.await()
            }
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { library.scan() }
        moved.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { library.scan() }
        again.complete(Unit)
        first.await()
        second.await()
        library.scan()
        assertEquals(before, files()["/b/song"])
    }

    @Test
    fun `re-adding a folder does not save a song that is no longer there`() = runBlocking {
        device.put("/m", "song", Tags("A", artist = "X", durationMs = 100_000), 10, 10)
        library.addFolder("/m", "M")
        library.like(saved().single(), true)
        library.removeFolder("/m")
        device.put("/m", "song", Tags("B", artist = "Y", durationMs = 200_000), 20, 20)
        library.addFolder("/m", "M")
        assertEquals(listOf("B"), saved().map { it.title })
    }

    @Test
    fun `an album counts present tracks when a disk goes`() = runBlocking {
        for (root in listOf("/a", "/b")) {
            device.put(root, "song", Tags("Song $root", album = "R", albumArtist = "X"))
            library.addFolder(root, root)
        }
        assertEquals(2, saved(Kind.ALBUM).single().count)
        device.lost += "/b"
        library.scan()
        assertEquals(1, saved(Kind.ALBUM).single().count)
        device.lost.clear()
        library.scan()
        assertEquals(2, saved(Kind.ALBUM).single().count)
    }

    @Test
    fun `a new picture replaces the old one`() = runBlocking {
        device.put("/m", "song", Tags("A", durationMs = 9_000), 10, 10, Cover("cover:old"))
        library.addFolder("/m", "M")
        device.put("/m", "song", Tags("A", durationMs = 9_000), 20, 20, Cover("cover:new"))
        library.scan()
        assertEquals(Cover("cover:new"), saved().single().cover)
    }

    @Test
    fun `two copies on separate disks keep separate identities`() = runBlocking {
        val tags = Tags("Song", artist = "X", durationMs = 180_000)
        device.put("/a", "song", tags)
        library.addFolder("/a", "A")
        library.addFolder("/b", "B")
        val before = files().getValue("/a/song")
        device.put("/b", "song", tags)
        library.scan()
        assertEquals(before, files().getValue("/a/song"))
        assertNotEquals(before, files().getValue("/b/song"))
    }

    @Test
    fun `a parent lost while opening a file leaves the child usable until retry`() = runBlocking {
        val tags = Tags("Song", artist = "X", durationMs = 180_000)
        device.put("/m/a", "song", tags)
        library.addFolder("/m/a", "A")
        val before = files()
        library.like(saved().single(), true)
        device.put("/m", "new-address", tags)
        device.onTags = { _, _ ->
            device.lost += "/m"
            throw IOException()
        }
        library.addFolder("/m", "M")
        assertEquals(before, files())
        device.lost.clear()
        device.onTags = null
        library.addFolder("/m", "M")
        assertEquals(before.getValue("/m/a/song"), files().getValue("/m/new-address"))
    }

    @Test
    fun `an ambiguous exchange keeps the identities at their paths`() = runBlocking {
        val a = Tags("A", "X", durationMs = 180_000)
        val b = Tags("B", "Y", durationMs = 180_000)
        device.put("/m", "1", a, 10, 10)
        device.put("/m", "2", b, 20, 20)
        device.put("/m", "3", b, 20, 20)
        library.addFolder("/m", "M")
        val before = files()
        device.put("/m", "1", b, 20, 20)
        device.put("/m", "2", a, 10, 10)
        device.put("/m", "3", a, 10, 10)
        library.scan()
        assertEquals(before, files())
    }

    @Test
    fun `a failed read on return leaves the favorite detached until retry`() = runBlocking {
        device.put("/m", "song", Tags("A"))
        library.addFolder("/m", "M")
        val original = saved().single()
        library.like(original, true)
        library.removeFolder("/m")
        device.put("/m", "song", Tags("A"), bytes = 2, unreadable = true)
        library.addFolder("/m", "M")
        assertEquals(emptyMap(), files())
        assertEquals(emptyList(), saved())
        device.put("/m", "song", Tags("A"), bytes = 2)
        library.scan()
        assertEquals(original.id, saved().single().id)
    }

    @Test
    fun `moved song replaced by an equal-duration song keeps its like`() = runBlocking {
        device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "Old", artist = "Ana", durationMs = 100_000),
            bytes = 5_000,
            modifiedAtMs = 1,
        )
        library.addFolder("/m", "Music")
        val old = saved().single()
        library.like(old, true)

        device.move("/m", "a/1.mp3", "/m", "a/2.mp3")
        device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "New", artist = "Bob", durationMs = 100_000),
            bytes = 6_000,
            modifiedAtMs = 2,
        )
        library.scan()

        val tracks = saved().associateBy { it.title }
        val kept = tracks.getValue("Old")
        val fresh = tracks.getValue("New")
        val marks = library.marks.await { fresh.id in it.saved }

        assertEquals(old.id, kept.id)
        assertEquals(true, kept.id in marks.liked)
        assertNotEquals(old.id, fresh.id)
        assertEquals(false, fresh.id in marks.liked)
    }

    @Test
    fun `three equal-duration songs rotating paths keep their identities`() = runBlocking {
        device.put("/m", "1", Tags("A", "X", durationMs = 180_000), 10, 10)
        device.put("/m", "2", Tags("B", "Y", durationMs = 180_000), 20, 20)
        device.put("/m", "3", Tags("C", "Z", durationMs = 180_000), 30, 30)
        library.addFolder("/m", "M")
        val before = files()
        device.move("/m", "1", toPath = "t")
        device.move("/m", "3", toPath = "1")
        device.move("/m", "2", toPath = "3")
        device.move("/m", "t", toPath = "2")
        library.scan()
        val after = files()
        assertEquals(before["/m/1"], after["/m/2"])
        assertEquals(before["/m/2"], after["/m/3"])
        assertEquals(before["/m/3"], after["/m/1"])
    }

    @Test
    fun `liked album becomes saved again when its removed folder returns`() = runBlocking {
        device.put(
            "/m",
            "1.mp3",
            Tags(title = "One", album = "Record", albumArtist = "Art", durationMs = 100_000),
        )
        library.addFolder("/m", "M")
        val album = saved(Kind.ALBUM).single()
        library.like(album, true)

        library.removeFolder("/m")
        val likedAfterRemove =
            library.shelf(Shelf.LIKED, Universe.MUSIC, setOf(Kind.ALBUM)).first().single()
        assertEquals(0, likedAfterRemove.count)
        assertEquals(emptyList(), saved(Kind.ALBUM))

        library.addFolder("/m", "M")
        val savedAlbums = saved(Kind.ALBUM)
        assertEquals(listOf(album.id), savedAlbums.map { it.id })
        assertEquals(1, savedAlbums.single().count)
    }

    @Test
    fun `removing a folder with a liked track unsaves its unliked album until return`() =
        runBlocking {
            device.put(
                "/m",
                "1.mp3",
                Tags(title = "One", album = "Record", albumArtist = "Art", durationMs = 100_000),
            )
            library.addFolder("/m", "M")
            val album = saved(Kind.ALBUM).single()
            val song = saved().single()
            library.like(song, true)

            library.removeFolder("/m")
            assertEquals(emptyList(), saved(Kind.ALBUM))

            library.addFolder("/m", "M")
            val returned = saved(Kind.ALBUM)
            assertEquals(listOf(album.id), returned.map { it.id })
            assertEquals(1, returned.single().count)
        }

    @Test
    fun `failed read of a changed file at a missing path keeps song unavailable`() = runBlocking {
        device.put("/m", "song.mp3", Tags("A", durationMs = 100_000), bytes = 1_000)
        library.addFolder("/m", "M")
        val song = saved().single()

        device.remove("/m", "song.mp3")
        library.scan()
        library.marks.await { song.id in it.unavailable }

        device.put(
            "/m",
            "song.mp3",
            Tags("B", durationMs = 200_000),
            bytes = 2_000,
            unreadable = true,
        )
        library.scan()
        val missing =
            env.query("SELECT missing FROM file WHERE location = ?", "/m/song.mp3") {
                it.getLong(0)
            }
        assertEquals(listOf(1L), missing)
    }
}
