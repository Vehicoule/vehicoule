package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.sha256Hex

class SongExtrasTest {
    private val address = "$SITE/picture"
    private val cover = Cover(address)
    private val name = "cover-" + sha256Hex(address.encodeToByteArray())

    @Test
    fun `songs share a cover until the last removal`() = downloadsTest {
        val a = item().copy(cover = cover)
        val b = item("mast").copy(cover = cover)
        val image = original("image", 291)
        server.http.routeBytes(address, image, headers = mapOf("Content-Type" to "image/png"))
        for (song in listOf(a, b)) {
            downloads.start(song)
            done(song.id)
        }
        assertContentEquals(image, disk.read(name))
        assertEquals(3, disk.list().size)
        downloads.remove(setOf(a.id))
        gone(setOf(a.id))
        assertContentEquals(image, disk.read(name))
        downloads.remove(setOf(b.id))
        gone(setOf(b.id))
        storage(0)
        assertTrue(disk.list().isEmpty())
    }

    @Test
    fun `each song asks for its own lyrics`() = downloadsTest {
        val songs = listOf(item(), item("mast"))
        for (song in songs) {
            server.http.routeText("$SITE/lyrics/${song.title}", "Clouds over glass")
            downloads.start(song)
            done(song.id)
        }
        val urls = server.http.requests.map { it.url }
        for (song in songs) assertTrue("$SITE/lyrics/${song.title}" in urls)
    }

    @Test
    fun `a cover outside the declared hosts is never requested`() = downloadsTest {
        val elsewhere = "https://other.example/cover"
        val song = item().copy(cover = Cover(elsewhere))
        server.http.routeBytes(elsewhere, original("picture", 291))
        downloads.start(song)
        done(song.id)
        assertTrue(server.http.requests.none { it.url == elsewhere })
        onlyFile(original(song.title))
    }

    @Test
    fun `a redirect outside the hosts and missing lyrics cannot break a song`() = downloadsTest {
        val song = item().copy(cover = cover)
        val elsewhere = "https://other.example/cover"
        server.http.routeText(address, "", 302, mapOf("Location" to elsewhere))
        downloads.start(song)
        done(song.id)
        val urls = server.http.requests.map { it.url }
        assertTrue(address in urls)
        assertTrue(elsewhere !in urls)
        onlyFile(original(song.title))
    }

    @Test
    fun `an unannounced cover over five megabytes leaves no partial file`() = downloadsTest {
        val song = item().copy(cover = cover)
        server.http.route(address) {
            FakeReply(chunks = List(6) { ByteArray(1024 * 1024) })
        }
        downloads.start(song)
        done(song.id)
        assertTrue(server.http.requests.any { it.url == address })
        onlyFile(original(song.title))
    }

    @Test
    fun `a song paused for space still fetches its cover once room is made`() = downloadsTest {
        val image = original("art", 1_200)
        server.http.routeBytes(address, image, headers = mapOf("Content-Type" to "image/png"))
        val song = item().copy(cover = cover)
        limit(500)
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        limit(null)
        done(song.id)
        assertContentEquals(image, disk.read(name))
    }

    @Test
    fun `a cover over the limit pauses the song even when the audio fits`() = downloadsTest {
        val image = original("art", 1_200)
        val audio = original("short-audio", 300)
        server.http.routeBytes(address, image, headers = mapOf("Content-Type" to "image/png"))
        server.respond = { Response(audio) }
        val song = item().copy(cover = cover)
        limit(500)
        downloads.start(song)
        val stopped =
            downloads.states
                .first { it[song.id]?.status in setOf(DownloadStatus.PAUSED, DownloadStatus.DONE) }
                .getValue(song.id)
        assertEquals(DownloadStatus.PAUSED, stopped.status)
        assertEquals(Problem.NO_SPACE, stopped.problem)
        limit(null)
        done(song.id)
        assertContentEquals(image, disk.read(name))
    }

    @Test
    fun `a cover and lyrics missed during a network failure are fetched on retry`() =
        downloadsTest {
            val image = original("art", 400)
            val song = item().copy(cover = cover)
            var coverTries = 0
            var lyricsTries = 0
            server.http.route(address) {
                if (++coverTries == 1) throw HttpFailed(HttpFailed.Reason.OFFLINE)
                FakeReply.bytes(image, headers = mapOf("Content-Type" to "image/png"))
            }
            server.http.route("$SITE/lyrics/${song.title}") {
                if (++lyricsTries == 1) throw HttpFailed(HttpFailed.Reason.OFFLINE)
                FakeReply.text("Salt on the sill")
            }
            server.respond = {
                if (it.number == 1) throw HttpFailed(HttpFailed.Reason.OFFLINE)
                Response(original(song.title))
            }
            downloads.start(song)
            done(song.id)
            assertContentEquals(image, disk.read(name))
            assertEquals(Answer.Ok(Lyrics.Plain("Salt on the sill")), engine.online.lyrics(song))
        }
}
