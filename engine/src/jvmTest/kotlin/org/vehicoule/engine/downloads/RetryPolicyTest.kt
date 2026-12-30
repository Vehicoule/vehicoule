package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem

class RetryPolicyTest {
    @Test
    fun `five attempts have four increasing delays before failure and manual retry works`() =
        downloadsTest {
            val song = item()
            val times = mutableListOf<Long>()
            server.resolve = {
                times += now
                500
            }
            downloads.start(song)
            assertEquals(Problem.PLUGIN_FAILED, status(song.id, DownloadStatus.FAILED).problem)
            assertEquals(
                listOf(0L, 2000L, 10000L, 40000L, 160000L),
                times.map { it - times.first() },
            )
            server.resolve = { 200 }
            downloads.resume(setOf(song.id))
            done(song.id)
            onlyFile(original(song.title))
        }

    @Test
    fun `not found and unavailable are final on the first attempt`() {
        for ((code, problem) in
            listOf(404 to Problem.NOT_FOUND, 410 to Problem.UNAVAILABLE)) downloadsTest {
            val song = item()
            server.resolve = { code }
            val start = now
            downloads.start(song)
            assertEquals(problem, status(song.id, DownloadStatus.FAILED).problem)
            assertEquals(listOf(song.title), server.opens)
            assertEquals(start, now)
            assertTrue(server.calls.isEmpty())
        }
    }

    @Test
    fun `a rate limit waits without spending one of the five attempts`() = downloadsTest {
        val song = item()
        server.resolve = {
            when (server.opens.size) {
                1 -> 429
                in 2..5 -> 500
                else -> 200
            }
        }
        downloads.start(song)
        done(song.id)
        assertEquals(6, server.opens.size)
        assertTrue(server.calls.single().at > 160000)
        onlyFile(original(song.title))
    }
}
