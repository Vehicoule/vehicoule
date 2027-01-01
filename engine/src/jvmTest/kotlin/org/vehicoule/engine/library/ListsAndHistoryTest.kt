package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.api.EntryId
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.historyGeneration
import org.vehicoule.engine.keep
import org.vehicoule.engine.makeList
import org.vehicoule.engine.recordPlay

class ListsAndHistoryTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `a list holds duplicates with distinct UUID entries and edits one copy alone`() =
        runBlocking {
            val a = track("a", "A")
            val b = track("b", "B")
            val list = env.library.makeList(Universe.MUSIC, "Mix", listOf(a, b, a))

            val initial = env.library.entries(list).first()
            assertEquals(listOf(a.id, b.id, a.id), initial.map { it.item.id })
            assertNotEquals(initial[0].id, initial[2].id)
            for (entry in initial) {
                assertEquals(entry.id.value, Uuid.parse(entry.id.value).toString())
            }

            // Moving the second copy before B leaves the first copy untouched.
            env.library.moveInList(initial[2].id, initial[1].id)
            val moved = env.library.entries(list).first()
            assertEquals(listOf(initial[0].id, initial[2].id, initial[1].id), moved.map { it.id })

            // Removing the second copy leaves the first copy.
            env.library.removeFromList(setOf(initial[2].id))
            val remaining = env.library.entries(list).first()
            assertEquals(listOf(initial[0].id, initial[1].id), remaining.map { it.id })
        }

    @Test
    fun `positions stay dense from zero across adds, moves and removals`() = runBlocking {
        val items = (1..5).map { track("t$it", "Track $it") }
        val list = env.library.makeList(Universe.MUSIC, "Dense", items.take(3))
        env.library.addToList(list, items.drop(3))

        suspend fun positions(): List<Long> =
            env.query(
                "SELECT position FROM user_list_entry WHERE list_id = ? ORDER BY position",
                list.value,
            ) {
                it.getLong(0)!!
            }

        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), positions())

        val e = env.library.entries(list).first()
        // Move forward (t1 before t4), then backward (t5 before t2), then remove two.
        env.library.moveInList(e[0].id, e[3].id)
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), positions())
        assertEquals(
            listOf(items[1].id, items[2].id, items[0].id, items[3].id, items[4].id),
            env.library.entries(list).first().map { it.item.id },
        )

        env.library.moveInList(e[4].id, e[1].id)
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), positions())
        assertEquals(
            listOf(items[4].id, items[1].id, items[2].id, items[0].id, items[3].id),
            env.library.entries(list).first().map { it.item.id },
        )

        env.library.removeFromList(setOf(e[4].id, e[2].id))
        assertEquals(listOf(0L, 1L, 2L), positions())
        assertEquals(
            listOf(items[1].id, items[0].id, items[3].id),
            env.library.entries(list).first().map { it.item.id },
        )
    }

    @Test
    fun `adding 2000 items to a list runs in one transaction`() = runBlocking {
        val list = env.library.makeList(Universe.MUSIC, "Big")
        val bulk = (0 until 2_000).map { track("b$it", "Bulk $it") }

        val ready = CompletableDeferred<Unit>()
        val seen = async {
            env.library.entries(list).onEach { ready.complete(Unit) }.take(2).toList()
        }
        withTimeout(15_000) {
            ready.await()
            env.library.addToList(list, bulk)
            val emissions = seen.await()
            assertEquals(listOf(0, 2_000), emissions.map { it.size })
            assertEquals(bulk.map { it.id }, emissions[1].map { it.item.id })
        }
        val positions =
            env.query(
                "SELECT position FROM user_list_entry WHERE list_id = ? ORDER BY position",
                list.value,
            ) {
                it.getLong(0)!!
            }
        assertEquals((0L until 2_000L).toList(), positions)
    }

    @Test
    fun `moveInList puts null last and ignores self or another list`() = runBlocking {
        val a = track("a", "A")
        val b = track("b", "B")
        val c = track("c", "C")
        val d = track("d", "D")
        val first = env.library.makeList(Universe.MUSIC, "First", listOf(a, b, c))
        val second = env.library.makeList(Universe.MUSIC, "Second", listOf(d))

        val e1 = env.library.entries(first).first()
        val e2 = env.library.entries(second).first()

        // Null puts it last.
        env.library.moveInList(e1[0].id, null)
        assertEquals(
            listOf(b.id, c.id, a.id),
            env.library.entries(first).first().map { it.item.id },
        )

        // Move before itself changes nothing.
        env.library.moveInList(e1[1].id, e1[1].id)
        assertEquals(
            listOf(b.id, c.id, a.id),
            env.library.entries(first).first().map { it.item.id },
        )

        // Move in front of an entry of another list changes nothing.
        env.library.moveInList(e1[1].id, e2[0].id)
        assertEquals(
            listOf(b.id, c.id, a.id),
            env.library.entries(first).first().map { it.item.id },
        )
        assertEquals(listOf(d.id), env.library.entries(second).first().map { it.item.id })
    }

    @Test
    fun `only items of the same universe are kept in a list`() = runBlocking {
        val song1 = track("s1", "Song 1")
        val song2 = track("s2", "Song 2")
        val movie = film("v1", "Movie")
        val novel = book("b1", "Novel")

        val list = env.library.makeList(Universe.MUSIC, "Music", listOf(song1, movie, novel))
        env.library.addToList(list, listOf(movie, song2, novel))

        assertEquals(
            listOf(song1.id, song2.id),
            env.library.entries(list).first().map { it.item.id },
        )
    }

    @Test
    fun `lists are ordered last changed first with count and up to four different covers`() =
        runBlocking {
            val c1 = Cover("cover:1", "cover:1s")
            val c2 = Cover("cover:2", "cover:2s")
            val c3 = Cover("cover:3", "cover:3s")
            val c4 = Cover("cover:4", "cover:4s")
            val c5 = Cover("cover:5", "cover:5s")

            val items =
                listOf(
                    track("t0", "No Cover", cover = null),
                    track("t1", "One", cover = c1),
                    track("t2", "Dup Cover", cover = c1),
                    track("t3", "Two", cover = c2),
                    track("t4", "Three", cover = c3),
                    track("t5", "Four", cover = c4),
                    track("t6", "Five", cover = c5),
                )

            env.clock = 1_000L
            val listA = env.library.makeList(Universe.MUSIC, "A", items)
            env.clock = 2_000L
            val listB = env.library.makeList(Universe.MUSIC, "B", listOf(items[1], items[1]))
            env.clock = 2_500L
            env.library.makeList(Universe.VIDEO, "Watchlist", listOf(film("v1", "Film")))

            val initial = env.library.lists(Universe.MUSIC).first()
            assertEquals(listOf(listB, listA), initial.map { it.id })
            assertEquals(2, initial[0].count)
            assertEquals(listOf(c1), initial[0].covers)
            assertEquals(7, initial[1].count)
            assertEquals(listOf(c1, c2, c3, c4), initial[1].covers)

            // Renaming list A makes it most recently changed.
            env.clock = 3_000L
            env.library.renameList(listA, "A Renamed")
            val renamed = env.library.lists(Universe.MUSIC).first()
            assertEquals(listOf(listA, listB), renamed.map { it.id })
            assertEquals("A Renamed", renamed[0].title)

            // Deleting list A removes only the list, not the tracks.
            env.library.deleteList(listA)
            assertEquals(listOf(listB), env.library.lists(Universe.MUSIC).first().map { it.id })
            assertTrue(env.database.use { itemQueries.exists(items[1].id.value).executeAsOne() })
        }

    @Test
    fun `unknown IDs never throw anywhere in the library`() = runBlocking {
        val missingItem = ItemId("no-such-item")
        val missingEntry = EntryId("no-such-entry")
        val song = track("s1", "Song")
        val list = env.library.makeList(Universe.MUSIC, "Real", listOf(song))
        val realEntry = env.library.entries(list).first().single().id

        assertEquals(emptyList(), env.library.entries(missingItem).first())
        env.library.renameList(missingItem, "Ghost")
        env.library.deleteList(missingItem)
        env.library.addToList(missingItem, listOf(song))
        env.library.removeFromList(setOf(missingEntry))
        env.library.moveInList(missingEntry, null)
        env.library.moveInList(missingEntry, realEntry)
        env.library.moveInList(realEntry, missingEntry)
        env.library.removeFolder("/no/such/folder")
        assertEquals(
            Answer.Failed(Problem.NOT_FOUND),
            FileOpener(env.database).open(track("missing-item"), false),
        )

        // The real list was left intact.
        assertEquals(listOf(realEntry), env.library.entries(list).first().map { it.id })
    }

    @Test
    fun `history is newest first, universe scoped and capped at 1000 rows`() = runBlocking {
        val song = track("s1", "Song")
        val movie = film("v1", "Movie")
        env.database.use {
            keep(song)
            keep(movie)
            for (i in 1..1_050) recordPlay(song.id, i * 1_000L, 60_000L)
            recordPlay(movie.id, 9_000_000L, 120_000L)
        }

        val musicHistory = env.library.history(Universe.MUSIC).first()
        assertEquals(1_000, musicHistory.size)
        assertEquals(1_050_000L, musicHistory.first().atMs)
        assertEquals(51_000L, musicHistory.last().atMs)
        assertEquals(
            listOf(movie.id),
            env.library.history(Universe.VIDEO).first().map { it.item.id },
        )
    }

    @Test
    fun `clearHistory uses Tables clearPlays so late plays from before the clear stay out`() =
        runBlocking {
            val song = track("s1", "Song")
            env.database.use {
                keep(song)
                recordPlay(song.id, 1_000L, 60_000L)
            }
            assertEquals(1, env.library.history(Universe.MUSIC).first().size)

            val before = env.database.use { historyGeneration(Universe.MUSIC) }
            env.library.clearHistory(Universe.MUSIC)
            assertEquals(emptyList(), env.library.history(Universe.MUSIC).first())

            // A late play that started before clearHistory must stay out.
            env.database.use {
                recordPlay(song.id, 2_000L, 90_000L, Universe.MUSIC, before)
                recordPlay(song.id, 6_000L, 60_000L)
            }
            assertEquals(
                listOf(6_000L),
                env.library.history(Universe.MUSIC).first().map { it.atMs },
            )
        }

    @Test
    fun `blank list titles are refused and hidden characters are stripped`() = runBlocking {
        assertEquals(
            Answer.Failed(Problem.UNAVAILABLE),
            env.library.createList(Universe.MUSIC, "", emptyList()),
        )
        assertEquals(
            Answer.Failed(Problem.UNAVAILABLE),
            env.library.createList(Universe.MUSIC, " \u0000\u202e\n", emptyList()),
        )
        val created = env.library.makeList(Universe.MUSIC, "  Mix\u0000\u202e ")
        assertEquals("Mix", env.library.lists(Universe.MUSIC).first().single().title)
        assertEquals(
            Answer.Failed(Problem.UNAVAILABLE),
            env.library.renameList(created, " \u0001\u202e "),
        )
        assertEquals(Answer.Ok(Unit), env.library.renameList(created, "New\u0000 Title"))
        assertEquals("New Title", env.library.lists(Universe.MUSIC).first().single().title)
    }
}
