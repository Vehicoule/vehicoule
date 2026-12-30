package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.FolderState
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.makeList

class ScanTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `a write that fails makes the folder FAILED, and the next scan repairs it`() = runBlocking {
        env.exec("CREATE TRIGGER full BEFORE INSERT ON file BEGIN SELECT RAISE(ABORT, 'full'); END")
        env.device.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
        env.library.addFolder("/m", "Music")
        env.library.folders.await { it.singleOrNull()?.state == FolderState.FAILED }

        env.exec("DROP TRIGGER full")
        env.library.scan()
        val repaired = env.library.folders.await { it.single().state == FolderState.READY }
        assertEquals(1, repaired.single().files)
    }

    @Test
    fun `a scan asked while the last one ends is really done`() = runBlocking {
        env.library.addFolder("/m", "Music")
        repeat(500) {
            env.device.listCalls.set(0)
            env.library.scan()
            assertEquals(1, env.device.listCalls.get(), "scan $it")
        }
    }

    @Test
    fun `a new file creates a saved track with random ID, tags, split artists and name fallback`() =
        runBlocking {
            env.device.put(
                "/m",
                "alb/01.flac",
                Tags(
                    title = "Lumière",
                    artist = "Ana ; Bob",
                    album = "Low Tide",
                    albumArtist = "Ana",
                    number = 3,
                    disc = 2,
                    year = 2024,
                    isrc = "ZZNOR2600001",
                    durationMs = 201_000,
                ),
                bytes = 4_000,
            )
            env.device.put("/m", "loose/my.demo.mp3", Tags(durationMs = 50_000), bytes = 2_000)
            env.device.put(
                "/m",
                "loose/corrupt.ogg",
                Tags(title = "Never"),
                bytes = 3_000,
                unreadable = true,
            )

            env.library.addFolder("/m", "Music")

            val tracks =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            assertEquals(setOf("Lumière", "my.demo", "corrupt"), tracks.keys)

            val tagged = tracks.getValue("Lumière")
            assertEquals(tagged.id.value, Uuid.parse(tagged.id.value).toString())
            assertEquals(Universe.MUSIC, tagged.universe)
            assertEquals(Kind.TRACK, tagged.kind)
            assertEquals(listOf("Ana", "Bob"), tagged.creators.map { it.name })
            assertTrue(tagged.creators.all { it.person != null })
            assertEquals(Codes(isrc = "ZZNOR2600001"), tagged.codes)
            assertEquals(3, tagged.number)
            assertEquals(2, tagged.group)
            assertEquals(2024, tagged.year)
            assertEquals(201_000L, tagged.durationMs)
            assertEquals("Low Tide", tagged.parent?.title)
            assertNotNull(tagged.parent?.id)

            val marks = env.library.marks.await { tagged.id in it.saved }
            assertTrue(tracks.getValue("my.demo").id in marks.saved)
            assertTrue(tracks.getValue("corrupt").id in marks.saved)
        }

    @Test
    fun `later scans never save again an item that the user removed`() = runBlocking {
        env.device.put(
            "/m",
            "a.mp3",
            Tags(title = "Keep Out", artist = "Ana", durationMs = 120_000),
            bytes = 5_000,
            modifiedAtMs = 1_000,
        )
        env.library.addFolder("/m", "Music")
        val item =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()

        env.library.save(listOf(item), false)
        env.library.marks.await { item.id !in it.saved }

        // Unchanged rescan, retag in place, and move must all keep it unsaved.
        env.library.scan()
        env.device.put(
            "/m",
            "a.mp3",
            Tags(title = "Keep Out (Edit)", artist = "Ana", durationMs = 120_000),
            bytes = 5_100,
            modifiedAtMs = 2_000,
        )
        env.library.scan()
        env.device.move("/m", "a.mp3", "/m", "b.mp3")
        env.library.scan()

        val marks = env.library.marks.first()
        assertFalse(item.id in marks.saved)
        assertEquals("Keep Out (Edit)", env.library.details(item).first().item.title)
        assertEquals(
            emptyList(),
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first(),
        )
    }

    @Test
    fun `a moved file keeps its item, cover, likes and lists within and across folders`() =
        runBlocking {
            val cover = Cover("cover:solo", "cover:solo_s")
            env.device.put(
                "/f1",
                "a/song.mp3",
                Tags(title = "Été", artist = "Ana", durationMs = 180_000),
                bytes = 9_000,
                modifiedAtMs = 1_000,
                cover = cover,
            )
            env.device.put(
                "/f1",
                "a/other.mp3",
                Tags(title = "Exact Len", artist = "Bob", durationMs = 210_000),
                bytes = 8_000,
                modifiedAtMs = 1_000,
            )
            env.device.put(
                "/f1",
                "a/zero.mp3",
                Tags(title = "Zero Len", artist = "Cid", durationMs = 0),
                bytes = 7_000,
                modifiedAtMs = 1_000,
            )
            env.device.put(
                "/f1",
                "a/sized.mp3",
                Tags(title = "Sized", artist = "Dan", durationMs = 160_000),
                bytes = 6_000,
                modifiedAtMs = 1_000,
            )
            env.library.addFolder("/f1", "One")
            env.library.addFolder("/f2", "Two")

            val initial =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            val ete = initial.getValue("Été")
            val exact = initial.getValue("Exact Len")
            val zero = initial.getValue("Zero Len")
            val sized = initial.getValue("Sized")
            for (item in listOf(ete, exact, zero, sized)) env.library.like(item, true)
            val list = env.library.makeList(Universe.MUSIC, "Keep", listOf(ete))

            // 1. Move within /f1 with folded-equal title/artist and duration within 2s; cover stays
            // even if new file returns null.
            env.device.move(
                "/f1",
                "a/song.mp3",
                "/f1",
                "b/moved.mp3",
                tags = Tags(title = "ete", artist = "ANA", durationMs = 181_500),
                cover = null,
                keepCover = false,
            )
            // 2. Move other.mp3 across folders: remove from /f1 first so it becomes missing, then
            // add to /f2 with different title and exact same non-zero duration.
            env.device.remove("/f1", "a/other.mp3")
            // 3. Move zero.mp3 with a different title and 0 duration: must NOT match (new item).
            env.device.move(
                "/f1",
                "a/zero.mp3",
                "/f1",
                "b/zero2.mp3",
                tags = Tags(title = "Different", artist = "Someone", durationMs = 0),
            )
            // 4. Move sized.mp3 with different bytes: must NOT match (new item).
            env.device.remove("/f1", "a/sized.mp3")
            env.device.put(
                "/f1",
                "b/sized-copy.mp3",
                Tags(title = "Sized", artist = "Dan", durationMs = 160_000),
                bytes = 6_999,
                modifiedAtMs = 2_000,
            )
            env.library.scan()

            env.device.put(
                "/f2",
                "relocated.mp3",
                Tags(title = "Renamed", artist = "Someone Else", durationMs = 210_000),
                bytes = 8_000,
                modifiedAtMs = 2_000,
            )
            env.library.scan()

            val after =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.id }
            val marks =
                env.library.marks.await {
                    it.liked.containsAll(listOf(ete.id, exact.id)) &&
                        ete.id !in it.unavailable &&
                        exact.id !in it.unavailable
                }

            assertTrue(ete.id in after)
            assertEquals(cover, after.getValue(ete.id).cover)
            assertTrue(ete.id in marks.liked)
            assertEquals(listOf(ete.id), env.library.entries(list).first().map { it.item.id })

            assertTrue(exact.id in after)
            assertEquals("Renamed", after.getValue(exact.id).title)
            assertTrue(exact.id in marks.liked)

            val diff = after.values.single { it.title == "Different" }
            assertNotEquals(zero.id, diff.id)
            assertFalse(diff.id in marks.liked)

            val newSized = after.values.single { it.title == "Sized" && it.id != sized.id }
            assertFalse(newSized.id in marks.liked)
        }

    @Test
    fun `a moved file whose old path was taken in the same pass keeps its item while the replacement gets a new one`() =
        runBlocking {
            env.device.put(
                "/m",
                "a/1.mp3",
                Tags(title = "Old", artist = "Ana", durationMs = 100_000),
                bytes = 5_000,
                modifiedAtMs = 1,
            )
            env.library.addFolder("/m", "Music")
            val old =
                env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()
            env.library.like(old, true)

            env.device.move("/m", "a/1.mp3", "/m", "a/2.mp3")
            env.device.put(
                "/m",
                "a/1.mp3",
                Tags(title = "New", artist = "Bob", durationMs = 55_000),
                bytes = 6_000,
                modifiedAtMs = 2,
            )
            env.library.scan()

            val tracks =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            val kept = tracks.getValue("Old")
            val fresh = tracks.getValue("New")
            val marks = env.library.marks.await { fresh.id in it.saved }

            assertEquals(old.id, kept.id)
            assertTrue(kept.id in marks.liked)
            assertFalse(kept.id in marks.unavailable)
            assertNotEquals(old.id, fresh.id)
            assertFalse(fresh.id in marks.liked)
        }

    @Test
    fun `another song at an old path is a new item and inherits nothing`() = runBlocking {
        env.device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "Original", artist = "Ana", durationMs = 100_000),
            bytes = 5_000,
            modifiedAtMs = 1,
        )
        env.library.addFolder("/m", "Music")
        val old = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()
        env.library.like(old, true)
        val list = env.library.makeList(Universe.MUSIC, "List", listOf(old))

        env.device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "Replacement", artist = "Bob", durationMs = 75_000),
            bytes = 6_000,
            modifiedAtMs = 2,
        )
        env.library.scan()

        val tracks = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first()
        val replacement = tracks.single { it.title == "Replacement" }
        val marks =
            env.library.marks.await { replacement.id in it.saved && old.id in it.unavailable }
        assertNotEquals(old.id, replacement.id)
        assertFalse(replacement.id in marks.liked)
        assertEquals(listOf(old.id), env.library.entries(list).first().map { it.item.id })
    }

    @Test
    fun `the same song with edited tags keeps its item and rewrites it everywhere`() = runBlocking {
        env.device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "Sunrise", artist = "Ana", durationMs = 150_000),
            bytes = 5_000,
            modifiedAtMs = 1,
        )
        env.library.addFolder("/m", "Music")
        val original =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()
        env.library.like(original, true)
        val list = env.library.makeList(Universe.MUSIC, "Favs", listOf(original))

        // Retagging changes file size and mtime, while exact non-zero duration identifies the same
        // song.
        env.device.put(
            "/m",
            "a/1.mp3",
            Tags(title = "Daybreak", artist = "Ana", durationMs = 150_000),
            bytes = 5_250,
            modifiedAtMs = 2,
        )
        env.library.scan()

        val tracks = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first()
        assertEquals(1, tracks.size)
        assertEquals(original.id, tracks.single().id)
        assertEquals("Daybreak", tracks.single().title)
        env.library.marks.await { original.id in it.liked }
        assertEquals(listOf("Daybreak"), env.library.entries(list).first().map { it.item.title })
        assertEquals("Daybreak", env.library.details(original).first().item.title)
        assertEquals(
            listOf(original.id),
            env.library.search("daybreak", Universe.MUSIC).map { it.id },
        )
        assertEquals(emptyList(), env.library.search("sunrise", Universe.MUSIC))
    }

    @Test
    fun `a deleted file becomes missing and unavailable while its item stays`() = runBlocking {
        env.device.put("/m", "1.mp3", Tags(title = "Fragile", durationMs = 100_000))
        env.library.addFolder("/m", "Music")
        val item =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()

        env.device.remove("/m", "1.mp3")
        env.library.scan()

        val marks = env.library.marks.await { item.id in it.unavailable }
        assertTrue(item.id in marks.saved)
        assertEquals(
            listOf(item.id),
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().map { it.id },
        )
        assertEquals(
            Answer.Failed(Problem.NOT_FOUND),
            FileOpener(env.database).open(item, false),
        )
        assertEquals(0, env.library.folders.await { it.singleOrNull()?.files == 0 }.single().files)
    }
}
