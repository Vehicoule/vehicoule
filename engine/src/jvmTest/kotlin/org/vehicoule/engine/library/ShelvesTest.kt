package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Creator
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Universe
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

class ShelvesTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    private suspend fun shelfIds(
        shelf: Shelf,
        universe: Universe = Universe.MUSIC,
        kinds: Set<Kind> = emptySet(),
        sort: Sort = Sort.ADDED,
    ): List<ItemId> = env.library.shelf(shelf, universe, kinds, sort).first().map { it.id }

    @Test
    fun `saved and liked follow added, title and creator sorts`() = runBlocking {
        val noCreator = track("none", "Aaron")
        val delta = track("delta", "Élan", creators = listOf(Creator("Delta")))
        val emile = listOf(Creator("Émile"))
        val em12 = track("em-1-2", "Mid", emile, Parent("Album A"), number = 2, group = 1)
        val em110 = track("em-1-10", "Early", emile, Parent("Album A"), number = 10, group = 1)
        val em21 = track("em-2-1", "Again", emile, Parent("Album A"), number = 1, group = 2)
        val emB = track("em-b", "Bravo", emile, Parent("Album B"), number = 1, group = 1)
        val emTieA = track("em-tie-a", "Alpha", emile, Parent("Album B"), number = 1, group = 1)
        val fox = track("fox", "Fable", creators = listOf(Creator("Fox")))
        val zoe = track("zoe", "Beta", creators = listOf(Creator("Zoe"), Creator("Ada")))

        val all = listOf(noCreator, delta, em110, em21, emB, emTieA, em12, fox, zoe)
        all.forEachIndexed { index, item ->
            env.clock = 1_000L + index * 100L
            env.library.save(listOf(item), true)
        }
        // Like in a different order than save to verify LIKED sorts by liked_at_ms.
        env.clock = 5_000L
        env.library.like(fox, true)
        env.clock = 6_000L
        env.library.like(delta, true)

        assertEquals(all.reversed().map { it.id }, shelfIds(Shelf.SAVED, sort = Sort.ADDED))
        assertEquals(listOf(delta.id, fox.id), shelfIds(Shelf.LIKED, sort = Sort.ADDED))
        assertEquals(
            listOf(noCreator, em21, emTieA, zoe, emB, em110, delta, fox, em12).map { it.id },
            shelfIds(Shelf.SAVED, sort = Sort.TITLE),
        )
        assertEquals(
            listOf(delta, em12, em110, em21, emTieA, emB, fox, zoe, noCreator).map { it.id },
            shelfIds(Shelf.SAVED, sort = Sort.CREATOR),
        )
        assertEquals(listOf(delta.id, fox.id), shelfIds(Shelf.LIKED, sort = Sort.TITLE))
        assertEquals(listOf(delta.id, fox.id), shelfIds(Shelf.LIKED, sort = Sort.CREATOR))
    }

    @Test
    fun `downloaded includes only done rows and follows added, title and creator sorts`() =
        runBlocking {
            val doneOld = track("d1", "Zebra", creators = listOf(Creator("Ana")))
            val doneNew = track("d2", "Alpha")
            val running = track("d3", "Running")
            val failed = track("d4", "Failed")
            env.database.use { for (item in listOf(doneOld, doneNew, running, failed)) keep(item) }
            env.setDownload(doneOld.id, "done", 1_000L)
            env.setDownload(doneNew.id, "done", 2_000L)
            env.setDownload(running.id, "running", 3_000L)
            env.setDownload(failed.id, "failed", 4_000L)

            assertEquals(
                listOf(doneNew.id, doneOld.id),
                shelfIds(Shelf.DOWNLOADED, sort = Sort.ADDED),
            )
            assertEquals(
                listOf(doneNew.id, doneOld.id),
                shelfIds(Shelf.DOWNLOADED, sort = Sort.TITLE),
            )
            assertEquals(
                listOf(doneOld.id, doneNew.id),
                shelfIds(Shelf.DOWNLOADED, sort = Sort.CREATOR),
            )
        }

    @Test
    fun `empty kinds includes every kind in the universe for saved, liked and downloaded`() =
        runBlocking {
            val song = track("t1", "Song")
            val record = album("a1", "Record")
            val artist = person("p1", "Artist")
            val movie = film("v1", "Movie")

            env.library.save(listOf(song, record, artist, movie), true)
            for (item in listOf(song, record, artist, movie)) env.library.like(item, true)
            env.setDownload(song.id, "done", 1_000L)
            env.setDownload(record.id, "done", 2_000L)
            env.setDownload(movie.id, "done", 3_000L)

            val allMusic = setOf(song.id, record.id, artist.id)
            assertEquals(allMusic, shelfIds(Shelf.SAVED).toSet())
            assertEquals(allMusic, shelfIds(Shelf.LIKED).toSet())
            assertEquals(setOf(song.id, record.id), shelfIds(Shelf.DOWNLOADED).toSet())
            assertEquals(listOf(record.id), shelfIds(Shelf.SAVED, kinds = setOf(Kind.ALBUM)))
            assertEquals(listOf(movie.id), shelfIds(Shelf.SAVED, universe = Universe.VIDEO))
        }

    @Test
    fun `resume keeps progress strictly between 0 and 0_95, excludes finished, last touched first`() =
        runBlocking {
            val zero = track("zero", "Zero")
            val early = track("early", "Early")
            val almost = track("almost", "Almost")
            val boundary = track("boundary", "Boundary")
            val done = track("done", "Done")
            val finished = track("finished", "Finished")
            val video = film("vid", "Video")
            env.database.use {
                for (item in listOf(zero, early, almost, boundary, done, finished, video)) keep(
                    item,
                )
            }
            env.setProgress(zero.id, 0L, 0.0, 10_000L)
            env.setProgress(early.id, 1_000L, 0.01, 2_000L)
            env.setProgress(almost.id, 170_000L, 0.94, 5_000L)
            env.setProgress(boundary.id, 171_000L, 0.95, 6_000L)
            env.setProgress(done.id, 180_000L, 1.0, 7_000L)
            env.setProgress(finished.id, 90_000L, 0.5, 9_000L)
            env.exec(
                "INSERT INTO mark(item_id, finished_at_ms) VALUES (?, ?)",
                finished.id.value,
                9_000L,
            )
            env.setProgress(video.id, 60_000L, 0.4, 8_000L)

            assertEquals(listOf(almost.id, early.id), shelfIds(Shelf.RESUME))
            assertEquals(listOf(video.id), shelfIds(Shelf.RESUME, universe = Universe.VIDEO))
        }

    @Test
    fun `recent and most played return only played items once when kinds is empty`() = runBlocking {
        val artist = person("p1", "Ana")
        val record = album("a1", "Low Tide", creators = listOf(Creator("Ana", artist.id)))
        val t1 =
            track("t1", "One", listOf(Creator("Ana", artist.id)), Parent("Low Tide", record.id))
        val t2 =
            track("t2", "Two", listOf(Creator("Ana", artist.id)), Parent("Low Tide", record.id))
        val t3 = track("t3", "Three")
        env.database.use {
            for (item in listOf(artist, record, t1, t2, t3)) keep(item)
            recordPlay(t1.id, 1_000L, 60_000L)
            recordPlay(t1.id, 5_000L, 60_000L)
            recordPlay(t2.id, 2_000L, 60_000L)
            recordPlay(t2.id, 7_000L, 60_000L)
            recordPlay(t3.id, 9_000L, 60_000L)
        }

        assertEquals(listOf(t3.id, t2.id, t1.id), shelfIds(Shelf.RECENT))
        assertEquals(listOf(t2.id, t1.id, t3.id), shelfIds(Shelf.MOST_PLAYED))
    }

    @Test
    fun `recent and most played roll up plays to album, series, book and person when in kinds`() =
        runBlocking {
            val ana = person("ana", "Ana")
            val bob = person("bob", "Bob")
            val albA = album("alb-a", "Album A")
            val albB = album("alb-b", "Album B")
            val t1 =
                track(
                    "t1",
                    "T1",
                    listOf(Creator("Ana", ana.id), Creator("Unlinked")),
                    Parent("Album A", albA.id),
                )
            val t2 = track("t2", "T2", listOf(Creator("Ana", ana.id)), Parent("Album A", albA.id))
            val t3 = track("t3", "T3", listOf(Creator("Bob", bob.id)), Parent("Album B", albB.id))
            val show = series("show", "Show")
            val ep = episode("ep1", "Ep 1", Parent("Show", show.id))
            val novel = book("novel", "Novel")
            val chap = chapter("ch1", "Ch 1", Parent("Novel", novel.id))

            env.database.use {
                for (item in listOf(ana, bob, albA, albB, t1, t2, t3, show, ep, novel, chap)) keep(
                    item,
                )
                recordPlay(t1.id, 100L, 60_000L)
                recordPlay(t1.id, 200L, 60_000L)
                recordPlay(t2.id, 300L, 60_000L)
                recordPlay(t2.id, 400L, 60_000L)
                recordPlay(t3.id, 500L, 60_000L)
                recordPlay(t3.id, 600L, 60_000L)
                recordPlay(t3.id, 700L, 60_000L)
                recordPlay(ep.id, 800L, 60_000L)
                recordPlay(chap.id, 900L, 60_000L)
            }

            assertEquals(
                listOf(albB.id, albA.id),
                shelfIds(Shelf.RECENT, kinds = setOf(Kind.ALBUM)),
            )
            assertEquals(
                listOf(albA.id, albB.id),
                shelfIds(Shelf.MOST_PLAYED, kinds = setOf(Kind.ALBUM)),
            )
            assertEquals(listOf(bob.id, ana.id), shelfIds(Shelf.RECENT, kinds = setOf(Kind.PERSON)))
            assertEquals(
                listOf(ana.id, bob.id),
                shelfIds(Shelf.MOST_PLAYED, kinds = setOf(Kind.PERSON)),
            )
            assertEquals(
                listOf(show.id),
                shelfIds(Shelf.MOST_PLAYED, Universe.VIDEO, setOf(Kind.SERIES)),
            )
            assertEquals(listOf(novel.id), shelfIds(Shelf.RECENT, Universe.BOOKS, setOf(Kind.BOOK)))
        }

    @Test
    fun `suggested picks old favourites most played first and fills under ten with oldest never-played saved`() =
        runBlocking {
            val oldPlay = env.clock - 40L * DAY_MS
            val recentPlay = env.clock - 5L * DAY_MS

            val oldTop = track("old-top", "Old Top")
            val oldThree = track("old-three", "Old Three")
            val likedNever = track("liked-never", "Liked Never")
            val oldTwo = track("old-two", "Old Two")
            val recentLiked = track("recent-liked", "Recent Liked")

            env.database.use {
                for (item in listOf(oldTop, oldThree, likedNever, oldTwo, recentLiked)) keep(item)
                repeat(5) { recordPlay(oldTop.id, oldPlay + it * 1_000L, 60_000L) }
                repeat(3) { recordPlay(oldThree.id, oldPlay + it * 1_000L, 60_000L) }
                repeat(2) { recordPlay(oldTwo.id, oldPlay + it * 1_000L, 60_000L) }
                recordPlay(recentLiked.id, recentPlay, 60_000L)
            }
            env.library.like(likedNever, true)
            env.library.save(listOf(likedNever), true)
            env.library.like(recentLiked, true)

            val savedNever = (1..10).map { track("saved-$it", "Saved $it") }
            savedNever.forEachIndexed { index, item ->
                env.clock = 10_000L + index * 1_000L
                env.library.save(listOf(item), true)
            }
            env.clock = 100L * DAY_MS

            assertEquals(
                listOf(oldTop.id, oldThree.id, likedNever.id) + savedNever.take(7).map { it.id },
                shelfIds(Shelf.SUGGESTED),
            )

            // Once 10+ revisit items exist, saved-never-played items are not added.
            for (i in 1..9) env.library.like(track("extra-$i", "Extra $i"), true)
            val fullSuggested = shelfIds(Shelf.SUGGESTED)
            assertEquals(12, fullSuggested.size)
            assertEquals(
                emptySet(),
                fullSuggested.toSet() intersect savedNever.map { it.id }.toSet(),
            )
        }

    @Test
    fun `suggested rolls up plays for album and person kinds`() = runBlocking {
        val oldPlay = env.clock - 40L * DAY_MS
        val recentPlay = env.clock - 3L * DAY_MS

        val oldAlbum = album("alb-old", "Old Album")
        val recentAlbum = album("alb-recent", "Recent Album")
        val tOld = track("t-old", "T Old", parent = Parent("Old Album", oldAlbum.id))
        val tRecent = track("t-recent", "T Recent", parent = Parent("Recent Album", recentAlbum.id))

        env.database.use {
            for (item in listOf(oldAlbum, recentAlbum, tOld, tRecent)) keep(item)
            repeat(3) { recordPlay(tOld.id, oldPlay + it * 1_000L, 60_000L) }
            repeat(4) { recordPlay(tRecent.id, recentPlay + it * 1_000L, 60_000L) }
        }

        assertEquals(listOf(oldAlbum.id), shelfIds(Shelf.SUGGESTED, kinds = setOf(Kind.ALBUM)))
    }

    @Test
    fun `rolled-up most played counts a play once per person even when credited twice`() =
        runBlocking {
            val ana = person("ana", "Ana")
            val bob = person("bob", "Bob")
            val duet = track("t1", "Duet", listOf(Creator("Ana", ana.id), Creator("Ana", ana.id)))
            val solo = track("t2", "Solo", listOf(Creator("Bob", bob.id)))

            env.database.use {
                for (item in listOf(ana, bob, duet, solo)) keep(item)
                repeat(2) { recordPlay(duet.id, 100L + it * 10L, 60_000L) }
                repeat(3) { recordPlay(solo.id, 200L + it * 10L, 60_000L) }
            }

            assertEquals(
                listOf(bob.id, ana.id),
                shelfIds(Shelf.MOST_PLAYED, kinds = setOf(Kind.PERSON)),
            )
        }

    @Test
    fun `resume, recent, most played and suggested ignore sort and cap at 100 items`() =
        runBlocking {
            val oldBase = env.clock - 40L * DAY_MS
            val tracks =
                (1..120).map { i ->
                    track(
                        "t$i",
                        "Song ${"%03d".format(200 - i)}",
                        creators = listOf(Creator("A${200 - i}")),
                    )
                }
            env.database.use {
                for ((index, item) in tracks.withIndex()) {
                    keep(item)
                    val count = if (index < 110) 3 else 4
                    repeat(count) { p ->
                        recordPlay(item.id, oldBase + index * 10_000L + p * 100L, 60_000L)
                    }
                }
            }
            tracks.forEachIndexed { index, item ->
                env.setProgress(item.id, 30_000L, 0.25, 1_000L + index)
            }

            for (shelf in listOf(Shelf.RESUME, Shelf.RECENT, Shelf.MOST_PLAYED, Shelf.SUGGESTED)) {
                val byAdded = shelfIds(shelf, sort = Sort.ADDED)
                assertEquals(100, byAdded.size, "$shelf size")
                assertEquals(byAdded, shelfIds(shelf, sort = Sort.TITLE), "$shelf ignores TITLE")
                assertEquals(
                    byAdded,
                    shelfIds(shelf, sort = Sort.CREATOR),
                    "$shelf ignores CREATOR",
                )
            }
        }

    @Test
    fun `a shelf emits only when its items change and liking a saved song never rebuilds saved`() =
        runBlocking {
            val first = track("t1", "First")
            val unSaved = track("t2", "Other")
            val second = track("t3", "Second")
            env.clock = 1_000L
            env.library.save(listOf(first), true)

            val ready = CompletableDeferred<Unit>()
            val seen = async {
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC)
                    .onEach { ready.complete(Unit) }
                    .take(2)
                    .toList()
            }
            withTimeout(5_000) {
                ready.await()
                env.library.like(first, true)
                env.library.finish(listOf(first, unSaved), true)
                env.clock = 2_000L
                env.library.save(listOf(second), true)
                assertEquals(
                    listOf(listOf(first.id), listOf(second.id, first.id)),
                    seen.await().map { list -> list.map { it.id } },
                )
            }
        }
}
