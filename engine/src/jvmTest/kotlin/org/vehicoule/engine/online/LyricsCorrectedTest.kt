package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.merge
import org.vehicoule.engine.plugins.FakeReply

/** What the user changes in the lyrics of a track: their version, their file, their times. */
class LyricsCorrectedTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private val song = song("song")

    private fun song(id: String) =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = "Harbour Lights",
            creators = listOf(Creator("Ana Ferreira")),
            durationMs = 200_000L,
        )

    private suspend fun LocalEngine.withPlugin() {
        env.http.routeMethod("lyr", "lyrics") {
            FakeReply.text(
                """[
                    {"title":"Harbour Lights (Live)","creators":["Ana Ferreira"],"durationMs":260000,"synced":"[00:09.00]Live"},
                    {"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"synced":"[00:02.00]<00:02.00>Right <00:03.00>one"},
                    {"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Words alone"},
                    {"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Words alone"}
                ]""",
            )
        }
        install(bridgePluginJs("lyr", methods = listOf("lyrics")))
    }

    private fun lines(answer: Answer<Lyrics>) =
        assertIs<Lyrics.Synced>(assertIs<Answer.Ok<Lyrics>>(answer).value).lines.map {
            it.startMs to it.text
        }

    @Test
    fun `the versions come the likeliest first, and the one chosen stays`() = runBlocking {
        env.run {
            withPlugin()
            library.save(listOf(song), true)
            assertEquals(listOf(2_000L to "Right one"), lines(online.lyrics(song)))

            val all = (online.lyricsVersions(song) as Answer.Ok).value
            assertEquals(listOf(true, false, true), all.map { it.synced })
            assertEquals(listOf(true, false, false), all.map { it.current })
            assertEquals("Harbour Lights (Live)", all.last().title)

            assertEquals(Answer.Ok(Lyrics.Plain("Words alone")), online.chooseLyrics(song, all[1]))
            assertEquals(Answer.Ok(Lyrics.Plain("Words alone")), online.lyrics(song))
            assertEquals(
                listOf(false, true, false),
                (online.lyricsVersions(song) as Answer.Ok).value.map { it.current },
            )
        }
        env.run {
            assertEquals(Answer.Ok(Lyrics.Plain("Words alone")), online.lyrics(song))
        }
    }

    @Test
    fun `lines move from what their text says, and another version starts from zero`() =
        runBlocking {
            env.run {
                withPlugin()
                // Not in the library: what the user corrects puts it there.
                val _ = online.moveLyrics(song, 500)
                val moved = online.moveLyrics(song, 1_500)
                assertEquals(listOf(3_500L to "Right one"), lines(moved))
                assertEquals(moved, online.lyrics(song))
                val lyrics = assertIs<Lyrics.Synced>((moved as Answer.Ok).value)
                assertEquals(1_500L, lyrics.laterMs)
                assertEquals(listOf(3_500L, 4_500L), lyrics.lines[0].words.map { it.startMs })

                assertEquals(listOf(0L to "Right one"), lines(online.moveLyrics(song, -5_000)))
                // Nothing is lost at the start of the song.
                assertEquals(listOf(2_000L to "Right one"), lines(online.moveLyrics(song, 0)))

                val live = (online.lyricsVersions(song) as Answer.Ok).value.last()
                val _ = online.moveLyrics(song, 1_000)
                assertEquals(listOf(9_000L to "Live"), lines(online.chooseLyrics(song, live)))
            }
        }

    @Test
    fun `what a file moves and what the user moves are added before the song starts`() =
        runBlocking {
            env.run {
                val file = "[offset:1000]\n[00:00.50]<00:00.50>One <00:00.80>two"
                assertEquals(
                    listOf(0L to "One two"),
                    lines(online.readLyrics(song, file.encodeToByteArray())),
                )
                val moved = online.moveLyrics(song, 1_000)
                assertEquals(listOf(500L to "One two"), lines(moved))
                val words = assertIs<Lyrics.Synced>((moved as Answer.Ok).value).lines[0].words
                assertEquals(listOf(500L, 800L), words.map { it.startMs })
            }
        }

    @Test
    fun `a plugin that answers with spaces has no lyrics`() = runBlocking {
        env.http.routeMethod("lyr", "lyrics") {
            FakeReply.text(
                """[{"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"plain":" \n "}]""",
            )
        }
        env.run {
            install(bridgePluginJs("lyr", methods = listOf("lyrics")))
            assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(song))
        }
    }

    @Test
    fun `a file is read with its times or without, and a wrong one changes nothing`() =
        runBlocking {
            env.run {
                val read = online.readLyrics(song, "[ar:Ana]\n[00:01.00]Été".encodeToByteArray())
                assertEquals(listOf(1_000L to "Été"), lines(read))

                val notFound = Answer.Failed(Problem.NOT_FOUND)
                assertEquals(notFound, online.readLyrics(song, byteArrayOf(1, 0, 2, 0)))
                assertEquals(notFound, online.readLyrics(song, "[ar:Ana]\n\n".encodeToByteArray()))
                assertEquals(
                    notFound,
                    online.readLyrics(song, ByteArray(300_000) { 'a'.code.toByte() }),
                )
                assertEquals(read, online.lyrics(song))

                assertEquals(
                    Answer.Ok(Lyrics.Plain("One\n\nTwo")),
                    online.readLyrics(song, "[ti:Song]\nOne\n\nTwo\n".encodeToByteArray()),
                )
                // Without times, there is nothing to move.
                assertEquals(notFound, online.moveLyrics(song, 500))
            }
        }

    @Test
    fun `a text is read whatever wrote it`() {
        assertEquals("Été", readText("Été".toByteArray(Charsets.UTF_8)))
        assertEquals("Été", readText("\ufeffÉté".toByteArray(Charsets.UTF_8)))
        assertEquals("Été", readText("\ufeffÉté".toByteArray(Charsets.UTF_16LE)))
        assertEquals("Été", readText("\ufeffÉté".toByteArray(Charsets.UTF_16BE)))
        assertEquals("Été", readText("Été".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("", readText(ByteArray(0)))
        assertEquals("", readText("\ufeff".toByteArray(Charsets.UTF_16LE)))
        assertNull(readText(byteArrayOf(73, 68, 51, 0, 0)))
    }

    @Test
    fun `the same song found twice keeps the lyrics that were corrected`() = runBlocking {
        env.run {
            val other = song("other")
            library.save(listOf(song, other), true)
            val words = "Mine".encodeToByteArray()
            val _ = online.readLyrics(song, words)
            env.database.use { assertEquals(true, merge(song.id, other.id)) }
            assertEquals(Answer.Ok(Lyrics.Plain("Mine")), online.lyrics(other))
        }
    }
}
