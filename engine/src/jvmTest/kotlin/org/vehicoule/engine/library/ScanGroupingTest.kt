package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Cover
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags

class ScanGroupingTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `albums group by folded title and album artist or parent folder with keys, creators, count and year`() =
        runBlocking {
            // Same album across two directories via albumArtist (different case/accents), agreeing
            // year 2022.
            env.device.put(
                "/m",
                "cd1/1.mp3",
                Tags("T1", "Ana", "Été", "Ana", year = 2022, durationMs = 100_000),
            )
            env.device.put(
                "/m",
                "cd2/2.mp3",
                Tags("T2", "Bob", "ete", "ANA", year = 2022, durationMs = 101_000),
            )

            // Without albumArtist: grouped per parent folder; mixed artists -> no album creator;
            // disagreeing years -> null year.
            env.device.put(
                "/m",
                "mix/1.mp3",
                Tags("M1", "Ann", "Hits", year = 2020, durationMs = 102_000),
            )
            env.device.put(
                "/m",
                "mix/2.mp3",
                Tags("M2", "Bob", "Hits", year = 2021, durationMs = 103_000),
            )
            // Same title "Hits" in another parent folder with one shared artist -> separate album
            // with creator Cid.
            env.device.put(
                "/m",
                "solo/1.mp3",
                Tags("S1", "Cid", "Hits", year = 2019, durationMs = 104_000),
            )

            env.library.addFolder("/m", "Music")

            val albums = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first()
            assertEquals(3, albums.size)

            val keys =
                env.query("SELECT key, item_id FROM folder_item WHERE key LIKE 'album%'") {
                        it.getString(0)!! to it.getString(1)!!
                    }
                    .toMap()
            val eteId = checkNotNull(keys["album\nete\nana"])
            val mixId = checkNotNull(keys["album\nhits\n/mix"])
            val soloId = checkNotNull(keys["album\nhits\n/solo"])

            val byId = albums.associateBy { it.id.value }
            val ete = byId.getValue(eteId)
            val mix = byId.getValue(mixId)
            val solo = byId.getValue(soloId)

            assertEquals(listOf("Ana"), ete.creators.map { it.name })
            assertEquals(2, ete.count)
            assertEquals(2022, ete.year)

            assertEquals(emptyList(), mix.creators)
            assertEquals(2, mix.count)
            assertNull(mix.year)

            assertEquals(listOf("Cid"), solo.creators.map { it.name })
            assertEquals(1, solo.count)
            assertEquals(2019, solo.year)

            // Deleting one track updates album count to present tracks only.
            env.device.remove("/m", "cd2/2.mp3")
            env.library.scan()
            val updatedEte =
                env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first().single {
                    it.id.value == eteId
                }
            assertEquals(1, updatedEte.count)

            // Adding a new track to the same album reuses the existing album ID.
            env.device.put(
                "/m",
                "cd2/3.mp3",
                Tags("T3", "Ana", "Été", "Ana", year = 2022, durationMs = 105_000),
            )
            env.library.scan()
            val afterAdd = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first()
            assertEquals(3, afterAdd.size)
            assertEquals(2, afterAdd.single { it.id.value == eteId }.count)
        }

    @Test
    fun `each distinct folded artist name becomes an unsaved person linked from creators`() =
        runBlocking {
            env.device.put("/m", "1.mp3", Tags("One", "Émile; Bob", durationMs = 100_000))
            env.device.put("/m", "2.mp3", Tags("Two", "emile", durationMs = 101_000))
            env.library.addFolder("/m", "Music")

            val keys =
                env.query("SELECT key, item_id FROM folder_item WHERE key LIKE 'person%'") {
                        it.getString(0)!! to it.getString(1)!!
                    }
                    .toMap()
            val emileId = checkNotNull(keys["person\nemile"])
            val bobId = checkNotNull(keys["person\nbob"])
            assertEquals(2, keys.size)

            val tracks =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            val one = tracks.getValue("One")
            val two = tracks.getValue("Two")
            assertEquals(listOf(emileId, bobId), one.creators.map { it.person?.value })
            assertEquals(listOf(emileId), two.creators.map { it.person?.value })

            val marks = env.library.marks.await { one.id in it.saved }
            assertFalse(emileId in marks.saved.map { it.value })
            assertFalse(bobId in marks.saved.map { it.value })

            val emilePage = env.library.details(person(emileId, "Émile")).first()
            assertEquals(setOf(one.id, two.id), emilePage.content.items.map { it.id }.toSet())
        }

    @Test
    fun `cover is asked once per album from the first file with one, or for a loose track, and shown on album tracks`() =
        runBlocking {
            val albCover = Cover("cover:alb1", "cover:alb1_s")
            val fallbackCover = Cover("cover:alb2", "cover:alb2_s")
            val looseCover = Cover("cover:loose", "cover:loose_s")

            // Album 1: every file has a cover -> device.cover must be called only once.
            env.device.put(
                "/a1",
                "1.mp3",
                Tags("A1", album = "Alb1", albumArtist = "Ana", durationMs = 100_000),
                cover = albCover,
            )
            env.device.put(
                "/a1",
                "2.mp3",
                Tags("A2", album = "Alb1", albumArtist = "Ana", durationMs = 101_000),
                cover = albCover,
            )
            env.device.put(
                "/a1",
                "3.mp3",
                Tags("A3", album = "Alb1", albumArtist = "Ana", durationMs = 102_000),
                cover = albCover,
            )
            env.library.addFolder("/a1", "A1")
            assertEquals(1, env.device.coverCalls.getAndSet(0))

            // Adding a 4th track to Alb1 must not ask for cover again.
            env.device.put(
                "/a1",
                "4.mp3",
                Tags("A4", album = "Alb1", albumArtist = "Ana", durationMs = 103_000),
                cover = albCover,
            )
            env.library.scan()
            assertEquals(0, env.device.coverCalls.get())

            // Album 2: only one file has a cover -> the album finds it and every track shows it.
            env.device.put(
                "/a2",
                "1.mp3",
                Tags("B1", album = "Alb2", albumArtist = "Bob", durationMs = 100_000),
                cover = null,
            )
            env.device.put(
                "/a2",
                "2.mp3",
                Tags("B2", album = "Alb2", albumArtist = "Bob", durationMs = 101_000),
                cover = fallbackCover,
            )
            env.device.put(
                "/a2",
                "3.mp3",
                Tags("B3", album = "Alb2", albumArtist = "Bob", durationMs = 102_000),
                cover = null,
            )
            // Loose track without album gets its own cover.
            env.device.put(
                "/a2",
                "loose.mp3",
                Tags("Loose", durationMs = 103_000),
                cover = looseCover,
            )
            env.library.addFolder("/a2", "A2")

            val tracks =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            val albums =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM))
                    .first()
                    .associateBy { it.title }

            assertEquals(albCover, albums.getValue("Alb1").cover)
            for (name in listOf("A1", "A2", "A3", "A4")) {
                assertEquals(albCover, tracks.getValue(name).cover)
            }
            assertEquals(fallbackCover, albums.getValue("Alb2").cover)
            for (name in listOf("B1", "B2", "B3")) {
                assertEquals(fallbackCover, tracks.getValue(name).cover)
            }
            assertEquals(looseCover, tracks.getValue("Loose").cover)

            // Rescanning unchanged files never asks for covers again.
            env.device.coverCalls.set(0)
            env.library.scan()
            assertEquals(0, env.device.coverCalls.get())
        }

    @Test
    fun `artists and albums whose names differ only by voiced marks stay separate`() = runBlocking {
        env.device.put(
            "/music",
            "1.mp3",
            Tags("One", artist = "ハル", album = "ハル", durationMs = 100_000),
        )
        env.device.put(
            "/music",
            "2.mp3",
            Tags("Two", artist = "バル", album = "バル", durationMs = 101_000),
        )
        env.library.addFolder("/music", "Music")

        val tracks =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first()
        val personIds = tracks.map { it.creators.single().person }.toSet()
        val albums =
            env.library
                .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM))
                .first()
                .map { it.title }
                .toSet()

        assertEquals(2, personIds.size)
        assertEquals(setOf("ハル", "バル"), albums)
    }
}

