package org.vehicoule.engine.library

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Universe
import org.vehicoule.engine.fold

class SpeedTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `20000 tracks search under 50 ms per keystroke`() = runBlocking {
        seedLargeLibrary()

        val (loaded, marksTime) =
            measureTimedValue {
                val lib = env.newLibrary()
                lib to lib.marks.await(30_000) { it.saved.size == 21_500 }
            }
        val (library, marks) = loaded
        assertEquals(21_500, marks.saved.size)

        val (savedTracks, savedTime) =
            measureTimedValue {
                library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK), Sort.TITLE).first()
            }
        assertEquals(20_000, savedTracks.size)

        val (suggestions, suggestedTime) =
            measureTimedValue { library.suggestions(Universe.MUSIC, env.clock).first() }
        assertTrue(suggestions.mixes.isNotEmpty())
        println("Suggestions out of 20,000 tracks: $suggestedTime")

        val ready = CompletableDeferred<Unit>()
        val observer = launch {
            library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK), Sort.TITLE).collect {
                ready.complete(Unit)
            }
        }
        ready.await()
        val song = savedTracks.first { it.id !in marks.liked }
        val refresh = CompletableDeferred<Unit>()
        val (likeTime, likeQueries) =
            env.database.countQueries(
                onQuery = { sql ->
                    if ("saved_at_ms IS NOT NULL" in sql && "FROM item" in sql)
                        refresh.complete(Unit)
                },
            ) {
                measureTime {
                    library.like(song, true)
                    withTimeout(5000) { refresh.await() }
                    env.database.use {}
                    library.marks.await { song.id in it.liked }
                }
            }
        observer.cancelAndJoin()
        val (progressTime, progressQueries) =
            env.database.countQueries {
                measureTime {
                    env.database.use {
                        sessionQueries.saveProgress(song.id.value, 5000, 0.25, env.clock)
                    }
                    library.marks.await { it.progress[song.id] == 0.25f }
                }
            }
        println(
            "Like with SAVED active=$likeTime, hydration queries=${likeQueries.count { "FROM creator" in it }}, progress=$progressTime, availability queries=${progressQueries.count { "FROM file" in it }}",
        )
        val queries = listOf("solstice", "lantern", "riviere", "velvet", "cascade", "1 1", "c s")
        val allTimes = mutableListOf<Pair<String, Duration>>()
        for (word in queries) {
            for (len in 1..word.length) {
                val prefix = word.substring(0, len)
                // The best of three: other work on the machine is not what is measured.
                val tries = List(3) { measureTimedValue { library.search(prefix, Universe.MUSIC) } }
                val (found, elapsed) = tries.minBy { it.duration }
                allTimes += prefix to elapsed
                assertTrue(found.isNotEmpty(), "expected results for '$prefix'")
                if (" " in prefix) println("Search '$prefix' took $elapsed")
            }
        }

        val maxSearch = allTimes.maxBy { it.second }
        val summary = allTimes.joinToString(", ") { (q, t) -> "$q=${t.inWholeMilliseconds}ms" }
        println(
            "20,000 tracks: marks=$marksTime, savedByTitle=$savedTime, " +
                "maxSearch=${maxSearch.first}:${maxSearch.second}, keystrokes=[$summary]",
        )
        assertTrue(maxSearch.second < 50.milliseconds, "Over budget: $maxSearch")
    }

    @Test
    fun `20000 unchanged tracks need no tags and a bounded number of file queries`() = runBlocking {
        seedLargeLibrary()
        repeat(20_000) { i ->
            env.device.put("/music", "a${i % 1500}/t$i.mp3", bytes = 4_000_000L + i)
        }
        val library = env.library
        library.marks.await(30_000) { it.saved.size == 21_500 }
        val (_, queries) = env.database.countQueries { library.scan() }
        assertEquals(1, env.device.listCalls.get())
        assertEquals(0, env.device.tagCalls.get())
        val fileQueries = queries.count { "FROM file" in it }
        assertTrue(fileQueries in 1..5, "file queries: $fileQueries")
    }

    private suspend fun seedLargeLibrary() {
        env.database.use {}
        val rng = Random(20261229)
        val firstWords =
            listOf(
                "Amber",
                "Birch",
                "Cascade",
                "Cedar",
                "Cinder",
                "Cobalt",
                "Drift",
                "Dune",
                "Echo",
                "Ember",
                "Étoile",
                "Fable",
                "Fjord",
                "Glacier",
                "Harbor",
                "Horizon",
                "Ivory",
                "Lantern",
                "Lumen",
                "Lumière",
                "Meadow",
                "Mirage",
                "Nebula",
                "Ochre",
                "Pebble",
                "Prism",
                "Quartz",
                "Rivière",
                "Solstice",
                "Velvet",
                "Willow",
                "Zephyr",
            )
        val secondWords =
            listOf(
                "Alley",
                "Breeze",
                "Canyon",
                "Chorus",
                "Crest",
                "Dawn",
                "Dusk",
                "Field",
                "Garden",
                "Hollow",
                "Island",
                "Lagoon",
                "March",
                "Nocturne",
                "Orchard",
                "Passage",
                "Prelude",
                "Ridge",
                "Shadow",
                "Shore",
                "Signal",
                "Spire",
                "Stream",
                "Summit",
                "Tide",
                "Trail",
                "Valley",
                "Voyage",
                "Waltz",
                "Wind",
            )

        fun pickName(i: Int): String =
            "${firstWords[rng.nextInt(firstWords.size)]} ${secondWords[rng.nextInt(secondWords.size)]} $i"

        BundledSQLiteDriver().open(env.dbPath).use { conn ->
            conn.execSQL("PRAGMA foreign_keys = ON")
            conn.execSQL("PRAGMA busy_timeout = 5000")
            conn.execSQL("BEGIN IMMEDIATE")
            try {
                conn.execSQL(
                    "INSERT INTO folder(location, name, problem) VALUES ('/music', 'Music', NULL)",
                )

                val insItem =
                    conn.prepare(
                        "INSERT INTO item(pk, id, universe, kind, title, sort_title, parent_id, parent_title, number, group_number, count, year, duration_ms) " +
                            "VALUES (?, ?, 'music', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    )
                val insCreator =
                    conn.prepare(
                        "INSERT INTO creator(item_id, position, name, person_id) VALUES (?, 0, ?, ?)",
                    )
                val insMark =
                    conn.prepare(
                        "INSERT INTO mark(item_id, saved_at_ms, liked_at_ms, finished_at_ms) VALUES (?, ?, ?, NULL)",
                    )
                val insFile =
                    conn.prepare(
                        "INSERT INTO file(location, folder, item_id, bytes, modified_at_ms, missing) VALUES (?, '/music', ?, ?, 1000, 0)",
                    )
                val insSearch =
                    conn.prepare(
                        "INSERT INTO item_search(rowid, title, parent, creators) VALUES (?, ?, ?, ?)",
                    )
                val insPlay =
                    conn.prepare(
                        "INSERT INTO play(item_id, started_at_ms, played_ms) VALUES (?, ?, 180000)",
                    )

                var pk = 1L
                val people = Array(800) { i -> "p$i" to pickName(i) }
                for ((id, name) in people) {
                    insItem.reset()
                    insItem.clearBindings()
                    insItem.bindLong(1, pk)
                    insItem.bindText(2, id)
                    insItem.bindText(3, "person")
                    insItem.bindText(4, name)
                    insItem.bindText(5, fold(name))
                    insItem.bindNull(6)
                    insItem.bindNull(7)
                    insItem.bindNull(8)
                    insItem.bindNull(9)
                    insItem.bindNull(10)
                    insItem.bindNull(11)
                    insItem.bindNull(12)
                    insItem.step()

                    insSearch.reset()
                    insSearch.clearBindings()
                    insSearch.bindLong(1, pk)
                    insSearch.bindText(2, fold(name))
                    insSearch.bindText(3, "")
                    insSearch.bindText(4, "")
                    insSearch.step()
                    pk++
                }

                val albums =
                    Array(1_500) { i ->
                        val artist = people[rng.nextInt(people.size)]
                        Triple("a$i", pickName(i), artist)
                    }
                for ((index, triple) in albums.withIndex()) {
                    val (id, title, artist) = triple
                    insItem.reset()
                    insItem.clearBindings()
                    insItem.bindLong(1, pk)
                    insItem.bindText(2, id)
                    insItem.bindText(3, "album")
                    insItem.bindText(4, title)
                    insItem.bindText(5, fold(title))
                    insItem.bindNull(6)
                    insItem.bindNull(7)
                    insItem.bindNull(8)
                    insItem.bindNull(9)
                    insItem.bindLong(10, 14)
                    insItem.bindLong(11, 2000L + (index % 26))
                    insItem.bindNull(12)
                    insItem.step()

                    insCreator.reset()
                    insCreator.clearBindings()
                    insCreator.bindText(1, id)
                    insCreator.bindText(2, artist.second)
                    insCreator.bindText(3, artist.first)
                    insCreator.step()

                    insMark.reset()
                    insMark.clearBindings()
                    insMark.bindText(1, id)
                    insMark.bindLong(2, 1_000L + index)
                    if (index % 10 == 0) insMark.bindLong(3, 5_000L + index)
                    else insMark.bindNull(3)
                    insMark.step()

                    insSearch.reset()
                    insSearch.clearBindings()
                    insSearch.bindLong(1, pk)
                    insSearch.bindText(2, fold(title))
                    insSearch.bindText(3, "")
                    insSearch.bindText(4, fold(artist.second))
                    insSearch.step()
                    pk++
                }

                for (i in 0 until 20_000) {
                    val id = "t$i"
                    val title = pickName(i)
                    val (albId, albTitle, artist) = albums[i % albums.size]
                    insItem.reset()
                    insItem.clearBindings()
                    insItem.bindLong(1, pk)
                    insItem.bindText(2, id)
                    insItem.bindText(3, "track")
                    insItem.bindText(4, title)
                    insItem.bindText(5, fold(title))
                    insItem.bindText(6, albId)
                    insItem.bindText(7, albTitle)
                    insItem.bindLong(8, (i % 15 + 1).toLong())
                    insItem.bindLong(9, 1L)
                    insItem.bindNull(10)
                    insItem.bindLong(11, 2000L + (i % 26))
                    insItem.bindLong(12, 150_000L + (i % 120) * 1_000L)
                    insItem.step()

                    insCreator.reset()
                    insCreator.clearBindings()
                    insCreator.bindText(1, id)
                    insCreator.bindText(2, artist.second)
                    insCreator.bindText(3, artist.first)
                    insCreator.step()

                    insMark.reset()
                    insMark.clearBindings()
                    insMark.bindText(1, id)
                    insMark.bindLong(2, 10_000L + i)
                    if (i % 10 == 0) insMark.bindLong(3, 20_000L + i) else insMark.bindNull(3)
                    insMark.step()

                    insFile.reset()
                    insFile.clearBindings()
                    insFile.bindText(1, "/music/$albId/$id.mp3")
                    insFile.bindText(2, id)
                    insFile.bindLong(3, 4_000_000L + i)
                    insFile.step()

                    insSearch.reset()
                    insSearch.clearBindings()
                    insSearch.bindLong(1, pk)
                    insSearch.bindText(2, fold(title))
                    insSearch.bindText(3, fold(albTitle))
                    insSearch.bindText(4, fold(artist.second))
                    insSearch.step()
                    pk++
                }

                for (i in 0 until 20_000) {
                    val trackIndex = rng.nextInt(20_000)
                    insPlay.reset()
                    insPlay.clearBindings()
                    insPlay.bindText(1, "t$trackIndex")
                    insPlay.bindLong(2, 1_000_000L + i * 1_000L)
                    insPlay.step()
                }

                insItem.close()
                insCreator.close()
                insMark.close()
                insFile.close()
                insSearch.close()
                insPlay.close()
                conn.execSQL("COMMIT")
            } catch (e: Throwable) {
                conn.execSQL("ROLLBACK")
                throw e
            }
        }
    }
}
