package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.vehicoule.engine.Connection

class DownloadedPlaybackTest {
    @Test fun `a local download wins even with a working plugin`() = playback(remove = false)

    @Test
    fun `a local download still plays offline without its plugin after restart`() =
        playback(remove = true)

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
