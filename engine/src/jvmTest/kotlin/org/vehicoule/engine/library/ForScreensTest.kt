package org.vehicoule.engine.library

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.api.Section
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.Tags
import org.vehicoule.engine.downloads.coverName
import org.vehicoule.engine.makeList
import org.vehicoule.engine.merge
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.recordPlay

class ForScreensTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    private val full =
        Item(
            ItemId("i"),
            Universe.BOOKS,
            Kind.CHAPTER,
            "A \"title\"",
            Section.MANGA,
            listOf(Creator("Ana", ItemId("p"), Source("north", "a")), Creator("Bo")),
            1,
            2,
            Cover("https://a.example/l", "https://a.example/s"),
            Codes(isbn = "3", imdb = "4"),
            Parent("Book", ItemId("b"), Source("north", "b")),
            5,
            6,
            7,
            true,
            Source("north", "i"),
        )

    @Test
    fun `an item comes back whole from its text`() {
        for (item in listOf(full, track("x", "X"))) assertEquals(
            item,
            env.library.itemFrom(env.library.textOf(item)),
        )
        assertNull(env.library.itemFrom("{}"))
        assertNull(env.library.itemFrom(env.library.textOf(full).replace("\"v\":1", "\"v\":2")))
    }

    @Test
    fun `a title is under its first letter without accent`() {
        val letters = mapOf("été" to "E", "Zed" to "Z", "1999" to "#", "(Oh)" to "#", "" to "#")
        assertEquals(letters, letters.mapValues { env.library.letterOf(it.key) })
        assertEquals("Я", env.library.letterOf("я"))
    }

    @Test
    fun `the artists are those of what is saved and those followed`() = runBlocking {
        env.device.put("/m", "1.mp3", Tags("One", "Ana"))
        env.device.put("/m", "2.mp3", Tags("Two", "Émile"))
        env.library.addFolder("/m", "M")
        val followed = Item(ItemId("zoe"), Universe.MUSIC, Kind.PERSON, "Zoe")
        env.library.like(followed, true)
        val seen = Item(ItemId("bo"), Universe.MUSIC, Kind.PERSON, "Bo")
        env.library.pin(seen, true)
        suspend fun names() =
            env.library.shelf(Shelf.PEOPLE, Universe.MUSIC, sort = Sort.TITLE).first().map {
                it.title
            }
        assertEquals(listOf("Ana", "Émile", "Zoe"), names())
        env.library.removeFolder("/m")
        assertEquals(listOf("Zoe"), names())
        assertTrue(env.library.shelf(Shelf.PEOPLE, Universe.VIDEO).first().isEmpty())
    }

    @Test
    fun `a like saves, taking it back does not remove, following does not save`() = runBlocking {
        val song = track("s", "Song")
        val person = Item(ItemId("p"), Universe.MUSIC, Kind.PERSON, "Ana")
        env.library.like(song, true)
        env.library.like(person, true)
        env.library.like(song, false)
        val marks = env.library.marks.await { it.liked == setOf(person.id) }
        assertEquals(setOf(song.id), marks.saved)
    }

    @Test
    fun `each kind has its own places in a search`() = runBlocking {
        val songs = List(5) { track("s$it", "Shore $it") }
        val album = Item(ItemId("a"), Universe.MUSIC, Kind.ALBUM, "Shore")
        env.library.save(songs + album, true)
        suspend fun found(kinds: Set<Kind>, limit: Int) =
            env.library.search("shore", Universe.MUSIC, kinds, limit).map { it.kind }
        assertEquals(6, found(emptySet(), 50).size)
        assertEquals(2, found(emptySet(), 2).size)
        assertEquals(
            listOf(Kind.TRACK, Kind.TRACK, Kind.ALBUM),
            found(setOf(Kind.TRACK, Kind.ALBUM), 2),
        )
        assertEquals(emptyList(), found(setOf(Kind.PLAYLIST), 2))
    }

    @Test
    fun `lists are found by their words and say where a song is`() = runBlocking {
        val song = track("s", "Song")
        val other = track("o", "Other")
        val summer = env.library.makeList(Universe.MUSIC, "Été au bord de l'eau", listOf(song))
        val winter = env.library.makeList(Universe.MUSIC, "Winter", listOf(other))
        suspend fun found(text: String) =
            env.library.searchLists(text, Universe.MUSIC).map { it.id }
        assertEquals(listOf(summer), found("eau ETE"))
        assertEquals(emptyList(), found(" "))
        assertEquals(setOf(summer), env.library.listsWith(song.id).first())
        env.library.addToList(winter, listOf(song))
        assertEquals(setOf(summer, winter), env.library.listsWith(song.id).first())
        env.database.use { merge(old = song.id, new = other.id) }
        assertEquals(setOf(summer, winter), env.library.listsWith(song.id).first())
    }

    @Test
    fun `clearing the history of one universe leaves the others`() = runBlocking {
        val song = track("s", "Song")
        val film = Item(ItemId("f"), Universe.VIDEO, Kind.FILM, "Film")
        env.library.save(listOf(song, film), true)
        env.database.use {
            recordPlay(song.id, 1, 60_000)
            recordPlay(film.id, 2, 60_000)
        }
        env.library.clearHistory(Universe.MUSIC)
        assertTrue(env.library.history(Universe.MUSIC).first().isEmpty())
        assertEquals(1, env.library.history(Universe.VIDEO).first().size)
    }

    @Test
    fun `what the device holds is marked`() = runBlocking {
        val songs = List(4) { track("s$it", "$it") }
        env.library.save(songs, true)
        env.setDownload(songs[0].id, "done", 1)
        env.setDownload(songs[1].id, "running", 1)
        env.setFolderAndFile("/m", "/m/2", songs[2].id)
        env.setFolderAndFile("/n", "/n/3", songs[3].id, problem = "access_lost")
        val onDevice = env.newLibrary().marks.await { it.saved.size == 4 }.onDevice
        assertEquals(setOf(songs[0].id, songs[2].id), onDevice)
    }

    @Test
    fun `a cover comes from the device first`() = runBlocking {
        val kept = File(env.dir, "covers").apply { mkdirs() }
        val downloads = File(env.dir, "downloads").apply { mkdirs() }
        val http = FakeHttp()
        val hosts = mutableListOf<String>()
        val covers = Covers(DiskFiles(kept), DiskFiles(downloads), http) { hosts }
        suspend fun bytes(address: String) = (covers.read(address) as Answer.Ok).value
        val notFound = Answer.Failed(Problem.NOT_FOUND)

        File(kept, "ab-l.jpg").writeBytes(byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), bytes("cover:ab-l"))
        for (bad in
            listOf("cover:none", "cover:../x", "file:///x", "http://a.example/c", "")) assertEquals(
            notFound,
            covers.read(bad),
        )

        val here = "https://a.example/here"
        File(downloads, coverName(here)).writeBytes(byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), bytes(here))
        assertTrue(http.requests.isEmpty())

        val there = "https://a.example/there"
        http.route(there) {
            FakeReply.text("", status = 302, headers = mapOf("location" to "https://b.example/c"))
        }
        http.route("https://b.example/c") { FakeReply.bytes(byteArrayOf(3)) }
        assertTrue(covers.read(there) is Answer.Failed)
        hosts += "b.example"
        assertContentEquals(byteArrayOf(3), bytes(there))
    }
}
