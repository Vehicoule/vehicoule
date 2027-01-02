package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Creator
import org.vehicoule.api.Parent
import org.vehicoule.api.Universe
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

class SearchTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `every word matches the start of a word in title, creator or parent without accents or case`() =
        runBlocking {
            val elegie =
                track(
                    "t1",
                    "Élégie d'été",
                    creators = listOf(Creator("Ana Ferreira")),
                    parent = Parent("Low Tide"),
                )
            val winter =
                track("t2", "Winter", creators = listOf(Creator("Léon")), parent = Parent("Frost"))
            env.database.use {
                keep(elegie)
                keep(winter)
            }

            assertEquals(
                listOf(elegie.id),
                env.library.search("ele fer", Universe.MUSIC).map { it.id },
            )
            assertEquals(
                listOf(elegie.id),
                env.library.search("ETE TIDE", Universe.MUSIC).map { it.id },
            )
            assertEquals(
                listOf(winter.id),
                env.library.search("LEO fro", Universe.MUSIC).map { it.id },
            )
            // Every word must match.
            assertEquals(emptyList(), env.library.search("ele winter", Universe.MUSIC))
            // Middle of a creator word is not a word start (and fallback only checks title).
            assertEquals(emptyList(), env.library.search("erreira", Universe.MUSIC))
        }

    @Test
    fun `fts5 syntax characters are harmless plain text`() = runBlocking {
        val rockRoll = track("t1", "Rock AND Roll (Part: 1)")
        env.database.use { keep(rockRoll) }

        val oddQueries =
            listOf(
                "\"",
                "\"rock\"",
                "*",
                "-",
                "AND",
                "OR",
                "NOT",
                "(",
                ")",
                ":",
                "title:rock",
                "NEAR(rock roll)",
                "rock*",
                "rock -roll",
                "*** --- :::",
            )
        for (query in oddQueries) {
            env.library.search(query, Universe.MUSIC)
        }
        // Minus must not act as FTS5 NOT operator.
        assertEquals(
            listOf(rockRoll.id),
            env.library.search("rock -roll", Universe.MUSIC).map { it.id },
        )
    }

    @Test
    fun `title matches rank before creator matches, which rank before parent matches`() =
        runBlocking {
            val titleMatch =
                track(
                    "t-title",
                    "Aurora",
                    creators = listOf(Creator("Zed")),
                    parent = Parent("Zed"),
                )
            val creatorMatch =
                track(
                    "t-creator",
                    "Beta",
                    creators = listOf(Creator("Aurora")),
                    parent = Parent("Zed"),
                )
            val parentMatch =
                track(
                    "t-parent",
                    "Alpha",
                    creators = listOf(Creator("Zed")),
                    parent = Parent("Aurora"),
                )
            env.database.use {
                keep(titleMatch)
                keep(creatorMatch)
                keep(parentMatch)
                repeat(10) { recordPlay(parentMatch.id, 1_000L + it, 60_000L) }
                repeat(5) { recordPlay(creatorMatch.id, 2_000L + it, 60_000L) }
            }
            env.library.like(parentMatch, true)
            env.library.like(creatorMatch, true)

            assertEquals(
                listOf(titleMatch.id, creatorMatch.id, parentMatch.id),
                env.library.search("aurora", Universe.MUSIC).map { it.id },
            )
        }

    @Test
    fun `within the same field match, liked or most played come first, then title`() = runBlocking {
        val liked = track("liked", "Horizon Zeta")
        val plain = track("plain", "Horizon Alpha")
        val playedMany = track("many", "Solstice Zeta")
        val playedOnce = track("once", "Solstice Alpha")
        val tieA = track("tie-a", "Meadow Élan")
        val tieB = track("tie-b", "Meadow Fable")
        env.database.use {
            for (item in listOf(liked, plain, playedMany, playedOnce, tieA, tieB)) keep(item)
            repeat(5) { recordPlay(playedMany.id, 1_000L + it, 60_000L) }
            recordPlay(playedOnce.id, 2_000L, 60_000L)
        }
        env.library.like(liked, true)

        assertEquals(
            listOf(liked.id, plain.id),
            env.library.search("horizon", Universe.MUSIC).map { it.id },
        )
        assertEquals(
            listOf(playedMany.id, playedOnce.id),
            env.library.search("solstice", Universe.MUSIC).map { it.id },
        )
        assertEquals(
            listOf(tieA.id, tieB.id),
            env.library.search("meadow", Universe.MUSIC).map { it.id },
        )
    }

    @Test
    fun `liked and played come first among more matches than asked, whatever their titles`() =
        runBlocking {
            val tracks = (100..160).map { track("t$it", "Cascade $it") }
            val liked = listOf(159, 131, 104)
            val plays = mapOf(160 to 3, 131 to 2, 150 to 2, 120 to 1)
            env.database.use {
                for (item in tracks) keep(item)
                for ((song, times) in plays) repeat(times) {
                    recordPlay(tracks[song - 100].id, song * 100L + it, 60_000L)
                }
            }
            for (song in liked) env.library.like(tracks[song - 100], true)
            val order =
                listOf(131, 104, 159, 160, 150, 120)
                    .map { tracks[it - 100] }
                    .let { known ->
                        (known + (tracks - known.toSet())).map { it.id }
                    }

            // By the start of a word, then from the middle of one. Fewer than the known ones,
            // as many, a few more, half of the matches, and all of them.
            for (text in listOf("cascade", "ascade")) for (limit in
                listOf(1, 2, 6, 7, 30, 31, 100)) {
                assertEquals(
                    order.take(limit),
                    env.library.search(text, Universe.MUSIC, limit = limit).map { it.id },
                    "$text, $limit",
                )
            }
        }

    @Test
    fun `falls back to folded title substring when prefix search finds nothing`() = runBlocking {
        val jp = track("jp", "夜の音楽会")
        val zh = track("zh", "北京秋天")
        val latin = track("latin", "Élégie")
        val exactPrefix = track("pref", "Egipto")
        val movie = film("v1", "夜の音楽会")
        env.database.use {
            for (item in listOf(jp, zh, latin, exactPrefix, movie)) keep(item)
        }

        assertEquals(listOf(jp.id), env.library.search("音楽", Universe.MUSIC).map { it.id })
        assertEquals(listOf(zh.id), env.library.search("京秋", Universe.MUSIC).map { it.id })
        // Fallback respects universe.
        assertEquals(listOf(movie.id), env.library.search("音楽", Universe.VIDEO).map { it.id })
        // When prefix search already finds a match, substring fallback is not used.
        assertEquals(
            listOf(exactPrefix.id),
            env.library.search("egi", Universe.MUSIC).map { it.id },
        )
        // Folded Latin substring works when nothing starts with it.
        assertEquals(listOf(latin.id), env.library.search("legie", Universe.MUSIC).map { it.id })
    }

    @Test
    fun `blank text gives nothing and universe and limit are respected`() = runBlocking {
        val tracks = (1..10).map { track("t$it", "Cascade ${"%02d".format(it)}") }
        val video = film("v1", "Cascade Film")
        val novel = book("b1", "Cascade Book")
        env.database.use {
            for (item in tracks + video + novel) keep(item)
        }

        assertEquals(emptyList(), env.library.search("", Universe.MUSIC))
        assertEquals(emptyList(), env.library.search("   \t\n  ", Universe.MUSIC))
        assertEquals(emptyList(), env.library.search("cascade", Universe.MUSIC, limit = 0))
        assertEquals(3, env.library.search("cascade", Universe.MUSIC, limit = 3).size)
        assertEquals(
            listOf(video.id),
            env.library.search("cascade", Universe.VIDEO).map { it.id },
        )
        assertEquals(
            listOf(novel.id),
            env.library.search("cascade", Universe.BOOKS).map { it.id },
        )
    }

    @Test
    fun `concurrent searches each return their own answer`() = runBlocking {
        val words = listOf("amber", "birch", "cedar", "dune", "ember")
        env.database.use {
            for (word in words) keep(track("id-$word", "$word song"))
        }

        val results =
            withTimeout(5_000) {
                words
                    .map { word -> async { word to env.library.search(word, Universe.MUSIC) } }
                    .awaitAll()
            }
        for ((word, found) in results) {
            assertTrue(found.size == 1 && found.single().id.value == "id-$word", "word=$word")
        }
    }

    @Test
    fun `a search never waits for a long write, and sees it once it is done`() = runBlocking {
        val before = track("t1", "Amber one")
        val after = track("t2", "Amber two")
        env.database.use { keep(before) }
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val writing =
            async(Dispatchers.IO) {
                env.database.use {
                    keep(after)
                    started.complete(Unit)
                    runBlocking { finish.await() }
                }
            }
        started.await()
        // A wait for the writer cannot be cancelled: let it end, or this test never would.
        val giveUp = launch {
            delay(5_000)
            finish.complete(Unit)
        }
        val found =
            try {
                env.library.search("amber", Universe.MUSIC)
            } finally {
                giveUp.cancel()
                finish.complete(Unit)
            }
        writing.await()

        assertEquals(listOf(before.id), found.map { it.id })
        assertEquals(
            listOf(before.id, after.id),
            env.library.search("amber", Universe.MUSIC).map { it.id },
        )
    }

    @Test
    fun `a search given up while it waits lets the next ones through`() = runBlocking {
        val gate = SearchGate()
        val first = CompletableDeferred<Unit>()
        lateinit var late: Job
        launch(start = CoroutineStart.UNDISPATCHED) {
            gate.run { first.await() }
            // Its turn has just come, and it has not started yet.
            late.cancel()
        }
        val older = async(start = CoroutineStart.UNDISPATCHED) { gate.run { "older" } }
        late = launch(start = CoroutineStart.UNDISPATCHED) { gate.run { error("cancelled") } }
        val typed = launch(start = CoroutineStart.UNDISPATCHED) { gate.run { error("cancelled") } }
        typed.cancelAndJoin()
        first.complete(Unit)
        assertEquals("older", withTimeout(5_000) { older.await() })
        assertEquals("next", withTimeout(5_000) { gate.run { "next" } })
    }
}
