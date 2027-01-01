package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Tags

class DownloadedPlaybackTest {
    @Test fun `a local download wins even with a working plugin`() = playback(remove = false)

    @Test
    fun `a local download still plays offline without its plugin after restart`() =
        playback(remove = true)

    @Test fun `a finished download wins over a scanned file`() = scanned(paused = false)

    @Test fun `a paused download leaves the scanned file playable`() = scanned(paused = true)

    @Test
    fun `a vanished or truncated download falls back and is repaired`() {
        for (missing in listOf(true, false)) downloadsTest {
            val song = item()
            downloads.start(song)
            done(song.id)
            val name = onlyFile(original(song.title))
            if (missing) disk.delete(name) else disk.write(name).close()
            val gate = Gate()
            server.respond = { Response(original(it.key), beforeRead = { gate.stop() }) }
            engine.player.play(listOf(song))
            assertTrue(sound.awaitLoads(1).single().media.http != null)
            gate.reached.await()
            gate.release()
            done(song.id)
            onlyFile(original(song.title))
            assertEquals(1, sound.loads.size)
            engine.player.play(listOf(song))
            assertEquals(disk.location(name), sound.awaitLoads(2).last().media.location)
            downloads.remove(setOf(song.id))
            storage(0)
            assertEquals(2, sound.loads.size)
        }
    }

    @Test
    fun `talk before a song is jumped over, online, downloaded and without its plugin`() =
        downloadsTest {
            server.skip =
                """[{"part":"intro","fromMs":0,"toMs":9000},{"part":"other","fromMs":0,"toMs":5000}]"""
            val song = item()
            suspend fun startsAt() =
                sound.loads.size.let { before ->
                    engine.player.play(listOf(song))
                    sound.awaitLoads(before + 1).last().startMs
                }
            assertEquals(5_000, startsAt())
            downloads.start(song)
            done(song.id)
            assertEquals(5_000, startsAt())
            assertNull(sound.loads.last().media.http)
            engine.plugins.remove("quay")
            restart()
            done(song.id)
            assertEquals(5_000, startsAt())
            downloads.remove(setOf(song.id))
            storage(0)
            reader().use { assertEquals("0", it.singleValue("SELECT count(*) FROM download_talk")) }
        }

    private fun scanned(paused: Boolean) = downloadsTest {
        val local = folders.put("music", "reed.ogg", Tags("Reed", durationMs = 120000))
        library.addFolder("music", "Music")
        val song = library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single()
        linkedSource(song, Source("quay", "reed"))
        val gate = Gate()
        if (paused)
            server.respond = { call ->
                Response(original(call.key), beforeRead = { if (it == CHUNK) gate.stop() })
            }
        downloads.start(song)
        val expected =
            if (paused) {
                gate.reached.await()
                downloads.pause(setOf(song.id))
                status(song.id, DownloadStatus.PAUSED)
                gate.release()
                assertTrue(disk.list().keys.single().endsWith(".part"))
                local.location
            } else {
                done(song.id)
                disk.location(onlyFile(original("reed")))
            }
        engine.player.play(listOf(song))
        val media = sound.awaitLoads(1).single().media
        assertEquals(expected, media.location)
        assertNull(media.http)
    }

    private fun playback(remove: Boolean) = downloadsTest {
        val song = item()
        downloads.start(song)
        done(song.id)
        val name = onlyFile(original(song.title))
        if (remove) {
            engine.plugins.remove("quay")
            network.connection.value = Connection.NONE
            restart()
            done(song.id)
        }
        val opens = server.opens.size
        engine.player.play(listOf(song))
        val media = sound.awaitLoads(1).single().media
        assertEquals(disk.location(name), media.location)
        assertNull(media.http)
        assertEquals(opens, server.opens.size)
    }
}
