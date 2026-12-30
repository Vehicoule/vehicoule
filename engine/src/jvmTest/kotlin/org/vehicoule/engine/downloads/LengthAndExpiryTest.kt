package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe

class LengthAndExpiryTest {
    @Test fun `normal EOF before the announced end fails`() = wrongLength(1)

    @Test fun `bytes past the announced end fail`() = wrongLength(-1)

    private fun wrongLength(delta: Int) = downloadsTest {
        val song = item()
        val bytes = original("short")
        server.respond = {
            Response(bytes, tag = null, ignoreRange = true, total = bytes.size + delta)
        }
        downloads.start(song)
        assertNotNull(status(song.id, DownloadStatus.FAILED).problem)
        assertTrue(server.calls.isNotEmpty())
        assertTrue(disk.list().keys.all { it.endsWith(".part") })
        assertTrue(library.shelf(Shelf.DOWNLOADED, Universe.MUSIC).first().isEmpty())
    }

    @Test
    fun `a partial reply cannot contradict its own content length`() = downloadsTest {
        val song = item()
        val bytes = original(song.title)
        server.respond = { Response(bytes, tag = null, length = bytes.size - 1) }
        downloads.start(song)
        assertNotNull(status(song.id, DownloadStatus.FAILED).problem)
        assertTrue(server.calls.isNotEmpty())
        assertTrue(disk.list().keys.all { it.endsWith(".part") })
    }

    @Test
    fun `each expiry code gets two fresh addresses and keeps the valid prefix`() {
        for (code in listOf(401, 403, 410)) downloadsTest {
            val song = item()
            val bytes = original("full")
            server.respond = {
                when (it.number) {
                    1 -> Response(bytes, cut = 101)
                    2,
                    3 -> Response(bytes, error = code)
                    else -> Response(bytes)
                }
            }
            downloads.start(song)
            done(song.id)
            onlyFile(bytes)
            assertEquals(4, server.calls.map { it.request.url }.distinct().size)
            assertEquals(4, server.opens.size)
            val retries = server.calls.drop(1)
            assertEquals(List(3) { "bytes=101-" }, retries.map { it.range })
            assertTrue(retries.all { it.validator == TAG })
            assertEquals(1, retries.map { it.at }.distinct().size)
        }
    }

    @Test
    fun `a third expired address cannot trigger another immediate renewal`() = downloadsTest {
        val song = item()
        server.respond = { Response(original("x"), error = 403) }
        downloads.start(song)
        assertNotNull(status(song.id, DownloadStatus.FAILED).problem)
        assertEquals(3, server.calls.count { it.at == server.calls.first().at })
        assertTrue(server.calls.groupBy { it.at }.all { it.value.size <= 3 })
    }
}
