package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Marks
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.itemId
import org.vehicoule.engine.keep
import org.vehicoule.engine.makeList
import org.vehicoule.engine.recordPlay

class MarksTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `every function receiving an item uses the ID returned by Tables keep`() = runBlocking {
        val source = Source("north", "t1")
        val existing = ItemId("mine")
        env.database.use {
            keep(track(existing.value, "Lumiere"))
            sourceQueries.put(source.plugin, source.id, existing.value, "match")
        }
        val incoming = track(itemId(source).value, "Lumiere", source = source)

        env.library.save(listOf(incoming), true)
        env.library.like(incoming, true)
        env.library.finish(listOf(incoming), true)
        val created = env.library.makeList(Universe.MUSIC, "Created", listOf(incoming))
        val other = env.library.makeList(Universe.MUSIC, "Other")
        env.library.addToList(other, listOf(incoming))

        val marks = env.library.marks.await { existing in it.finished }
        assertEquals(setOf(existing), marks.saved)
        assertEquals(setOf(existing), marks.liked)
        assertEquals(setOf(existing), marks.finished)
        assertEquals(listOf(existing), env.library.entries(created).first().map { it.item.id })
        assertEquals(listOf(existing), env.library.entries(other).first().map { it.item.id })
    }

    @Test
    fun `marks starts empty and loads all state in one go`() = runBlocking {
        val saved = track("s1", "Saved")
        val liked = track("l1", "Liked")
        val finished = track("f1", "Finished")
        val inProgress = track("p1", "In Progress")
        env.database.use {
            keep(saved)
            keep(liked)
            keep(finished)
            keep(inProgress)
        }
        env.exec(
            "INSERT INTO mark(item_id, saved_at_ms, liked_at_ms, finished_at_ms) VALUES (?, ?, NULL, NULL)",
            saved.id.value,
            1_000L,
        )
        env.exec(
            "INSERT INTO mark(item_id, saved_at_ms, liked_at_ms, finished_at_ms) VALUES (?, NULL, ?, NULL)",
            liked.id.value,
            2_000L,
        )
        env.exec(
            "INSERT INTO mark(item_id, saved_at_ms, liked_at_ms, finished_at_ms) VALUES (?, NULL, NULL, ?)",
            finished.id.value,
            3_000L,
        )
        env.setProgress(inProgress.id, 45_000L, 0.25, 4_000L)

        // A paused scope proves marks starts empty before its initial query runs.
        val paused = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
        try {
            assertEquals(Marks(), env.newLibrary(paused).marks.value)
        } finally {
            paused.cancel()
        }

        val live = env.newLibrary()
        val loaded = live.marks.await { it != Marks() }
        assertEquals(setOf(saved.id), loaded.saved)
        assertEquals(setOf(liked.id), loaded.liked)
        assertEquals(setOf(finished.id), loaded.finished)
        assertEquals(mapOf(inProgress.id to 0.25f), loaded.progress)
        assertEquals(setOf(saved.id, liked.id, finished.id, inProgress.id), loaded.unavailable)
    }

    @Test
    fun `marks follows table changes at once`() = runBlocking {
        val song = track("t1", "Song")
        env.setPlugin("north", enabled = true)

        env.library.save(listOf(song), true)
        val afterSave = env.library.marks.await { song.id in it.saved }
        assertTrue(song.id in afterSave.unavailable)

        env.database.use { sourceQueries.put("north", "t1", song.id.value, "origin") }
        val afterSource = env.library.marks.await { song.id !in it.unavailable }
        assertTrue(song.id in afterSource.saved)

        env.library.like(song, true)
        val afterLike = env.library.marks.await { song.id in it.liked }
        assertTrue(song.id in afterLike.liked)
    }

    @Test
    fun `unsaving keeps likes, lists, progress, history and downloads`() = runBlocking {
        val song = track("t1", "Keep Everything")
        env.library.save(listOf(song), true)
        env.library.like(song, true)
        val list = env.library.makeList(Universe.MUSIC, "Favorites", listOf(song))
        env.database.use { recordPlay(song.id, env.clock - 1_000L, 60_000L) }
        env.setProgress(song.id, 30_000L, 0.3, env.clock)
        env.setDownload(song.id, "done", env.clock)

        env.library.save(listOf(song), false)

        val marks = env.library.marks.await { song.id !in it.saved && song.id in it.liked }
        assertFalse(song.id in marks.saved)
        assertTrue(song.id in marks.liked)
        assertEquals(0.3f, marks.progress[song.id])
        assertEquals(emptyList(), env.library.shelf(Shelf.SAVED, Universe.MUSIC).first())
        assertEquals(listOf(song.id), env.library.entries(list).first().map { it.item.id })
        assertEquals(
            listOf(song.id),
            env.library.history(Universe.MUSIC).first().map { it.item.id },
        )
        assertEquals(
            listOf(song.id),
            env.library.shelf(Shelf.DOWNLOADED, Universe.MUSIC).first().map { it.id },
        )
    }

    @Test
    fun `a heart also saves, finish does not`() = runBlocking {
        val likedOnly = track("l1", "Liked")
        val finishedOnly = track("f1", "Finished")

        env.library.like(likedOnly, true)
        env.library.finish(listOf(finishedOnly), true)

        val marks =
            env.library.marks.await { likedOnly.id in it.liked && finishedOnly.id in it.finished }
        assertEquals(setOf(likedOnly.id), marks.saved)
        val saved = env.library.shelf(Shelf.SAVED, Universe.MUSIC).first()
        assertEquals(listOf(likedOnly.id), saved.map { it.id })
    }

    @Test
    fun `doing save, like or finish twice changes nothing and keeps the first date`() =
        runBlocking {
            val first = track("t1", "First")
            val second = track("t2", "Second")

            env.clock = 1_000L
            env.library.save(listOf(first), true)
            env.library.like(first, true)
            env.library.finish(listOf(first), true)

            env.clock = 2_000L
            env.library.save(listOf(second), true)
            env.library.like(second, true)

            env.clock = 3_000L
            env.library.save(listOf(first), true)
            env.library.like(first, true)
            env.library.finish(listOf(first), true)

            assertEquals(
                listOf(second.id, first.id),
                env.library.shelf(Shelf.SAVED, Universe.MUSIC, sort = Sort.ADDED).first().map {
                    it.id
                },
            )
            assertEquals(
                listOf(second.id, first.id),
                env.library.shelf(Shelf.LIKED, Universe.MUSIC, sort = Sort.ADDED).first().map {
                    it.id
                },
            )
            val dates =
                env.query(
                    "SELECT saved_at_ms, liked_at_ms, finished_at_ms FROM mark WHERE item_id = ?",
                    first.id.value,
                ) {
                    Triple(it.getLong(0), it.getLong(1), it.getLong(2))
                }
            assertEquals(listOf(Triple(1_000L, 1_000L, 1_000L)), dates)

            // Turning off twice is harmless.
            env.library.save(listOf(first), false)
            env.library.save(listOf(first), false)
            env.library.like(first, false)
            env.library.like(first, false)
            env.library.finish(listOf(first), false)
            env.library.finish(listOf(first), false)
            val after =
                env.library.marks.await { first.id !in it.saved && first.id !in it.finished }
            assertFalse(first.id in after.liked)
        }

    @Test
    fun `finish true resets progress position to zero without deleting the row`() = runBlocking {
        val withProgress = track("t1", "Started")
        val withoutProgress = track("t2", "Fresh")
        env.database.use {
            keep(withProgress)
            keep(withoutProgress)
        }
        env.setProgress(withProgress.id, 95_000L, 0.5, 1_000L, place = "ch2")

        val library = env.newLibrary()
        library.marks.await { withProgress.id in it.progress }

        library.finish(listOf(withProgress, withoutProgress), true)
        val marks =
            library.marks.await {
                withProgress.id in it.finished &&
                    withoutProgress.id in it.finished &&
                    withProgress.id !in it.progress
            }
        assertFalse(withProgress.id in marks.progress)

        val rows =
            env.query(
                "SELECT position_ms, fraction FROM progress WHERE item_id = ?",
                withProgress.id.value,
            ) {
                it.getLong(0) to it.getDouble(1)
            }
        assertEquals(listOf(0L to 0.0), rows)
    }

    @Test
    fun `finish false only removes the tick`() = runBlocking {
        val song = track("t1", "Song")
        env.database.use { keep(song) }
        env.exec(
            "INSERT INTO mark(item_id, finished_at_ms) VALUES (?, ?)",
            song.id.value,
            1_000L,
        )
        env.setProgress(song.id, 40_000L, 0.4, 2_000L)

        val library = env.newLibrary()
        library.marks.await { song.id in it.finished && song.id in it.progress }

        library.finish(listOf(song), false)
        val marks = library.marks.await { song.id !in it.finished }
        assertEquals(0.4f, marks.progress[song.id])
        val rows =
            env.query(
                "SELECT position_ms, fraction FROM progress WHERE item_id = ?",
                song.id.value,
            ) {
                it.getLong(0) to it.getDouble(1)
            }
        assertEquals(listOf(40_000L to 0.4), rows)
    }

    @Test
    fun `marks progress includes only fractions above zero`() = runBlocking {
        val zero = track("z", "Zero")
        val half = track("h", "Half")
        val full = track("f", "Full")
        val none = track("n", "None")
        env.database.use {
            keep(zero)
            keep(half)
            keep(full)
            keep(none)
        }
        env.setProgress(zero.id, 0L, 0.0, 1_000L)
        env.setProgress(half.id, 90_000L, 0.5, 2_000L)
        env.setProgress(full.id, 180_000L, 1.0, 3_000L)

        val library = env.newLibrary()
        val marks = library.marks.await { half.id in it.progress }
        assertEquals(mapOf(half.id to 0.5f, full.id to 1.0f), marks.progress)
    }

    @Test
    fun `marks unavailable covers only opened kinds with no present file, done download or enabled plugin`() =
        runBlocking {
            val bareTrack = track("bare-track")
            val bareFilm = film("bare-film")
            val bareEpisode = episode("bare-episode")
            val bareBook = book("bare-book")
            val bareChapter = chapter("bare-chapter")

            val missingFile = track("missing-file")
            val lostFolder = track("lost-folder")
            val failedFolder = track("failed-folder")
            val pendingDownload = track("pending-dl")
            val disabledPlugin = track("disabled-plugin")
            val removedPlugin = track("removed-plugin")

            val presentFile = track("present-file")
            val secondPresentFile = track("second-present")
            val doneDownload = track("done-dl")
            val enabledPlugin = track("enabled-plugin")

            val containerAlbum = album("alb")
            val containerPlaylist = Item(ItemId("pl"), Universe.MUSIC, Kind.PLAYLIST, "Playlist")
            val containerSeries = series("ser")
            val containerSeason = Item(ItemId("sea"), Universe.VIDEO, Kind.SEASON, "Season 1")
            val containerPerson = person("per")

            env.database.use {
                for (item in
                    listOf(
                        bareTrack,
                        bareFilm,
                        bareEpisode,
                        bareBook,
                        bareChapter,
                        missingFile,
                        lostFolder,
                        failedFolder,
                        pendingDownload,
                        disabledPlugin,
                        removedPlugin,
                        presentFile,
                        secondPresentFile,
                        doneDownload,
                        enabledPlugin,
                        containerAlbum,
                        containerPlaylist,
                        containerSeries,
                        containerSeason,
                        containerPerson,
                    )) keep(item)
                sourceQueries.put("off", "d1", disabledPlugin.id.value, "origin")
                sourceQueries.put("gone", "g1", removedPlugin.id.value, "origin")
                sourceQueries.put("on", "e1", enabledPlugin.id.value, "origin")
                sourceQueries.put("off", "d2", doneDownload.id.value, "origin")
            }

            env.setPlugin("on", enabled = true)
            env.setPlugin("off", enabled = false)
            env.setFolderAndFile(
                "/ok",
                "/ok/present.mp3",
                presentFile.id,
                problem = null,
                missing = false,
            )
            env.setFolderAndFile(
                "/ok",
                "/ok/missing.mp3",
                missingFile.id,
                problem = null,
                missing = true,
            )
            env.setFolderAndFile(
                "/ok",
                "/ok/m2.mp3",
                secondPresentFile.id,
                problem = null,
                missing = true,
            )
            env.setFolderAndFile(
                "/ok2",
                "/ok2/p2.mp3",
                secondPresentFile.id,
                problem = null,
                missing = false,
            )
            env.setFolderAndFile(
                "/lost",
                "/lost/a.mp3",
                lostFolder.id,
                problem = "access_lost",
                missing = false,
            )
            env.setFolderAndFile(
                "/fail",
                "/fail/a.mp3",
                failedFolder.id,
                problem = "failed",
                missing = false,
            )
            env.setDownload(pendingDownload.id, "running", 1_000L)
            env.setDownload(doneDownload.id, "done", 1_000L)

            val library = env.newLibrary()
            val marks = library.marks.await { bareTrack.id in it.unavailable }
            assertEquals(
                setOf(
                    bareTrack.id,
                    bareFilm.id,
                    bareEpisode.id,
                    bareBook.id,
                    bareChapter.id,
                    missingFile.id,
                    lostFolder.id,
                    failedFolder.id,
                    pendingDownload.id,
                    disabledPlugin.id,
                    removedPlugin.id,
                ),
                marks.unavailable,
            )
        }

    @Test
    fun `questions is an empty state flow`() {
        assertEquals(emptyList(), env.library.questions.value)
    }
}
