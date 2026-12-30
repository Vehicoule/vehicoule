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
