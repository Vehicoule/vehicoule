package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.FakeReply

/** Rule 19: lyrics caching, candidate matching, synced-vs-plain priority, and LRC parsing. */
class LyricsAndLrcTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun track(id: String, title: String = "Harbour Lights", durationMs: Long = 200_000L) =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = title,
            creators = listOf(Creator("Ana Ferreira")),
            durationMs = durationMs,
        )

    @Test
    fun `rule 19 - lyrics are cached for saved items, none expires after 30 days or on lyrics plugin add and update`() =
        runBlocking {
            env.http.routeMethod("lyr", "lyrics") { FakeReply.text("[]") }
            env.http.routeMethod("lyr2", "lyrics") {
                FakeReply.text(
                    """[{"title":"Other Song","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Plain text"}]""",
                )
            }

            val saved = track("lyr-saved")
            val other = track("lyr-other", title = "Other Song")
            env.run {
                install(bridgePluginJs("lyr", version = 1, methods = listOf("lyrics")))
                library.save(listOf(saved, other), true)

                // None is cached for 30 days.
                assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(saved))
                assertEquals(1, env.http.callsTo("https://lyr.example/lyrics").size)

                install(bridgePluginJs("unrelated", methods = listOf("search")))
                install(bridgePluginJs("unrelated", version = 2, methods = listOf("search")))
                env.clock += 30 * DAY_MS - 1
                assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(saved))
                assertEquals(1, env.http.callsTo("https://lyr.example/lyrics").size)

                // Past 30 days -> asked again, now found and cached in `lyrics` table.
                env.clock += 1
                env.http.routeMethod("lyr", "lyrics") {
                    FakeReply.text(
                        """[{"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"synced":"[00:01.00]First line\n[00:04.00]Second line"}]""",
                    )
                }
                val synced = assertIs<Answer.Ok<Lyrics>>(online.lyrics(saved)).value
                assertIs<Lyrics.Synced>(synced)
                assertEquals(2, env.http.callsTo("https://lyr.example/lyrics").size)

                // Adding a lyrics plugin forgets cached "none" immediately.
                env.http.routeMethod("lyr", "lyrics") { FakeReply.text("[]") }
                assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(other))
                install(bridgePluginJs("lyr2", version = 1, methods = listOf("lyrics")))
                val plain = assertIs<Answer.Ok<Lyrics>>(online.lyrics(other)).value
                assertEquals(Lyrics.Plain("Plain text"), plain)

                // Updating a lyrics plugin forgets cached "none" too.
                val third = track("lyr-third", title = "Third Song")
                library.like(third, true)
                env.http.routeMethod("lyr2", "lyrics") { FakeReply.text("[]") }
                assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(third))
                env.http.routeMethod("lyr", "lyrics") {
                    FakeReply.text(
                        """[{"title":"Third Song","creators":["Ana Ferreira"],"durationMs":200000,"instrumental":true}]""",
                    )
                }
                install(bridgePluginJs("lyr", version = 2, methods = listOf("lyrics")))
                assertEquals(Answer.Ok(Lyrics.Instrumental), online.lyrics(third))
                val before = env.http.requests.size
                assertEquals(Answer.Ok(Lyrics.Instrumental), online.lyrics(third))
                assertEquals(before, env.http.requests.size)
            }

            // Saved lyrics survive engine restart without calling the plugin again.
            val callsBeforeRestart = env.http.requests.size
            env.run {
                val cached = assertIs<Answer.Ok<Lyrics>>(online.lyrics(saved)).value
                assertEquals(
                    listOf(1000L to "First line", 4000L to "Second line"),
                    assertIs<Lyrics.Synced>(cached).lines.map { it.startMs to it.text },
                )
                assertEquals(callsBeforeRestart, env.http.requests.size)
            }
        }

    @Test
    fun `rule 19 - candidates judged like titles, synced requires within 2 s else plain, later synced beats earlier plain`() =
        runBlocking {
            env.http.routeMethod("plain-first", "lyrics") {
                // Rejects wrong artist & live version; picks matching remaster, > 2 s apart ->
                // plain!
                FakeReply.text(
                    """[
                        {"title":"Harbour Lights","creators":["Liam Novak"],"durationMs":200000,"synced":"[00:01.00]Wrong artist"},
                        {"title":"Harbour Lights (Live)","creators":["Ana Ferreira"],"durationMs":200000,"synced":"[00:01.00]Wrong live"},
                        {"title":"Harbour Lights (Remastered)","creators":["Ana Ferreira"],"durationMs":202001,"synced":"[00:01.00]Too far","plain":"Fallback plain"}
                    ]""",
                )
            }
            env.http.routeMethod("synced-second", "lyrics") {
                FakeReply.text(
                    """[{"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":202000,"synced":"[00:01.00]Exact sync"}]""",
                )
            }

            env.run {
                install(bridgePluginJs("plain-first", methods = listOf("lyrics")))
                // Alone: 2.001 s apart is SURE as a title, but > 2 s -> must downgrade to Plain!
                val onlyPlain = assertIs<Answer.Ok<Lyrics>>(online.lyrics(track("t-plain"))).value
                assertEquals(Lyrics.Plain("Fallback plain"), onlyPlain)

                // With synced-second after plain-first: synced within 2 s (exactly 2.0 s) wins
                // over earlier plain!
                install(bridgePluginJs("synced-second", methods = listOf("lyrics")))
                plugins.order(listOf("plain-first", "synced-second"))
                val winner = assertIs<Answer.Ok<Lyrics>>(online.lyrics(track("t-win"))).value
                val synced = assertIs<Lyrics.Synced>(winner)
                assertEquals(listOf("Exact sync"), synced.lines.map { it.text })
            }
        }

    @Test
    fun `rule 19 - parseLrc handles positive offset subtraction, repeated timestamps with moving words, and brackets`() {
        val lrc =
            """
            [ar:Ana Ferreira]
            [ti:Harbour Lights]
            [offset:500]
            [00:02.00]Sing along [chorus] now
            [00:10.00][00:30.00]<00:10.00>First <00:11.50>second
            """
                .trimIndent()

        val parsed = assertNotNull(parseLrc(lrc))
        assertEquals(3, parsed.lines.size)

        // Brackets inside a line stay intact; 2000 - 500 = 1500.
        assertEquals(1_500L, parsed.lines[0].startMs)
        assertEquals("Sing along [chorus] now", parsed.lines[0].text)

        // Repeated timestamp line: first at 9_500 ms, second at 29_500 ms; word times shift by
        // +20_000 ms.
        val firstRefrain = parsed.lines[1]
        assertEquals(9_500L, firstRefrain.startMs)
        assertEquals("First second", firstRefrain.text.trim())
        assertEquals(
            listOf(9_500L to "First", 11_000L to "second"),
            firstRefrain.words.map { it.startMs to it.text.trim() },
        )

        val secondRefrain = parsed.lines[2]
        assertEquals(29_500L, secondRefrain.startMs)
        assertEquals("First second", secondRefrain.text.trim())
        assertEquals(
            listOf(29_500L to "First", 31_000L to "second"),
            secondRefrain.words.map { it.startMs to it.text.trim() },
        )
    }

    @Test
    fun `rule 19 - parseLrc drops damaged lines without throwing and returns null when empty`() {
        val mixed =
            """
            [offset:not-a-number]
            plain line without timestamp
            [99:99.99]seconds over 59
            [ab:cd.ef]garbage time
            [00:-5.00]negative seconds
            [00:01.00unclosed bracket
            [9999999999999999999:00.00]overflow
            [00:03.00]Valid seconds
            [00:05.25]Valid fraction
            """
                .trimIndent()

        val parsed = assertNotNull(parseLrc(mixed))
        assertEquals(
            listOf(3_000L to "Valid seconds", 5_250L to "Valid fraction"),
            parsed.lines.map { it.startMs to it.text },
        )

        assertNull(parseLrc(""))
        assertNull(parseLrc("[ar:Ana Ferreira]\n[ti:Empty]"))
        assertNull(parseLrc("[99:99.99]only bad\nnot timed"))
    }

    @Test
    fun `rule 19 - parseLrc enforces 256 KB, 4096 lines, and 65536 words limits without throwing`() {
        // 1. Over 256 KB: text past 256 KB must not be parsed (either null or truncated).
        val over256Kb = "[00:01.00]" + "雪".repeat(90_000) + "\n[00:02.00]BEYOND_256KB"
        assertTrue(over256Kb.length < 262_144 && over256Kb.encodeToByteArray().size > 262_144)
        val bigResult = parseLrc(over256Kb)
        if (bigResult != null) {
            assertTrue(bigResult.lines.none { "BEYOND_256KB" in it.text })
        }

        // 2. Over 4,096 lines (5,000 short lines, well under 256 KB).
        fun time(i: Int) =
            (i / 60).toString().padStart(2, '0') +
                ":" +
                (i % 60).toString().padStart(2, '0') +
                ".00"
        val manyLines = (0 until 5_000).joinToString("\n") { "[${time(it)}]L$it" }
        val linesResult = parseLrc(manyLines)
        if (linesResult != null) {
            assertTrue(linesResult.lines.size <= 4_096)
        }

        // 3. Over 65,536 words via repeated timestamps (under 256 KB and under 4,096 lines).
        val timestamps = (0 until 100).joinToString("") { "[${time(it)}]" }
        val words = (0 until 700).joinToString("") { "<${time(it)}>w " }
        val wordBomb = "$timestamps$words"
        assertTrue(wordBomb.encodeToByteArray().size < 262_144)
        val wordsResult = parseLrc(wordBomb)
        if (wordsResult != null) {
            assertTrue(wordsResult.lines.sumOf { it.words.size } <= 65_536)
        }
    }

    @Test
    fun `enhanced LRC keeps words before the first word timestamp and handles unordered repeats`() {
        val parsed = assertNotNull(parseLrc("[00:10.00]Hello <00:10.50>world <00:11.00>now"))
        val line = parsed.lines.single()
        assertEquals("Hello world now", line.text)
        assertEquals(
            listOf(10_000L to "Hello", 10_500L to "world", 11_000L to "now"),
            line.words.map { it.startMs to it.text.trim() },
        )

        val endOnly = assertNotNull(parseLrc("[00:10.00]Hello world<00:12.00>"))
        assertEquals("Hello world", endOnly.lines.single().text)
        assertEquals(emptyList(), endOnly.lines.single().words)

        val unordered = assertNotNull(parseLrc("[00:30.00][00:10.00]Hello <00:10.50>world"))
        assertEquals(
            listOf(10_000L to 10_500L, 30_000L to 30_500L),
            unordered.lines.map { it.words[0].startMs to it.words[1].startMs },
        )
    }

    @Test
    fun `download asks for lyrics as background work behind a foreground tap`() = runBlocking {
        val searchEntered = CompletableDeferred<Unit>()
        val releaseSearch = CompletableDeferred<Unit>()
        val lyricsEntered = CompletableDeferred<Unit>()
        env.http.routeMethod("audio", "open") {
            FakeReply.text(openAudioJson("https://audio.example/song.mp3"))
        }
        env.http.routeBytes("https://audio.example/song.mp3", "sound".encodeToByteArray())
        env.http.routeMethod("lyr", "search") {
            searchEntered.complete(Unit)
            releaseSearch.await()
            FakeReply.text("""{"items":[]}""")
        }
        env.http.routeMethod("lyr", "lyrics") { body ->
            val title = body["arg"]?.toString().orEmpty()
            if ("Harbour Lights" in title) lyricsEntered.complete(Unit)
            FakeReply.text(
                """[{"title":"Other Track","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Tap first"}]""",
            )
        }

        val downloaded =
            track("dl-bg", title = "Harbour Lights").copy(source = Source("audio", "a1"))
        env.run {
            install(bridgePluginJs("audio", methods = listOf("open")))
            install(bridgePluginJs("lyr", methods = listOf("search", "lyrics")))
            val hold = this@runBlocking.async { searchDone("hold") }
            try {
                withTimeout(AWAIT_MS) { searchEntered.await() }
                downloads.start(downloaded)
                delay(250)
                // With one foreground call on lyr, background download lyrics must wait while a
                // foreground lyrics tap can still take the second slot immediately.
                assertEquals(
                    false,
                    lyricsEntered.isCompleted,
                    "download lyrics took a foreground slot",
                )
                assertEquals(
                    Answer.Ok(Lyrics.Plain("Tap first")),
                    withTimeout(AWAIT_MS) {
                        online.lyrics(track("tap-fg", title = "Other Track"))
                    },
                )
            } finally {
                releaseSearch.complete(Unit)
            }
            hold.await()
            withTimeout(AWAIT_MS) { lyricsEntered.await() }
            downloads.states.awaitFirst {
                it[downloaded.id]?.status == DownloadStatus.DONE
            }
        }
    }
}
