package org.vehicoule.engine.downloads

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem
import org.vehicoule.api.Source

class RetryPolicyTest {
    private val attempts = listOf(0L, 2000L, 10000L, 40000L, 160000L)

    @Test
    fun `five attempts have four increasing delays before failure and manual retry works`() =
        downloadsTest {
            val song = item()
            val times = CopyOnWriteArrayList<Long>()
            server.resolve = {
                times += now
                500
            }
            downloads.start(song)
            assertEquals(Problem.PLUGIN_FAILED, status(song.id, DownloadStatus.FAILED).problem)
            assertEquals(
                attempts,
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
    fun `transfer failures use all five attempts and the same backoff`() = downloadsTest {
        val song = item()
        server.respond = { Response(byteArrayOf(), error = 500) }
        downloads.start(song)
        assertNotNull(status(song.id, DownloadStatus.FAILED).problem)
        val times = server.calls.map { it.at }
        assertEquals(attempts, times.map { it - times.first() })
    }

    @Test
    fun `a rate limit waits without spending one of the five attempts`() = downloadsTest {
        val song = item()
        // Limit the transfer itself. A plugin error would start a real-time cooldown.
        server.respond = {
            val error =
                when (it.number) {
                    1 -> 429
                    in 2..5 -> 500
                    else -> null
                }
            Response(original(it.key), error = error)
        }
        downloads.start(song)
        done(song.id)
        val times = server.calls.map { it.at }
        assertEquals(6, times.size)
        assertTrue(times[1] > times[0])
        assertEquals(attempts, times.drop(1).map { it - times[1] })
        onlyFile(original(song.title))
    }

    @Test
    fun `a server that asks for fewer requests is not asked for the next song at once`() =
        downloadsTest {
            val songs = List(4) { item("song$it") }
            server.respond = {
                Response(original(it.key), error = if (it === server.calls.first()) 429 else null)
            }
            songs.forEach(downloads::start)
            fun refused() =
                server.calls.firstOrNull()?.let { call ->
                    states[songs.first { it.title == call.key }.id]?.status
                }
            // The clock jumps as soon as nothing is left to do here, even while a song opens on
            // another thread. Yielding holds it.
            while (refused() != DownloadStatus.WAITING) yield()
            // Not even the one that had its place already, and only waited for its turn.
            delay(BUSY_MS / 2)
            val end = TimeSource.Monotonic.markNow() + 500.milliseconds
            while (end.hasNotPassedNow()) yield()
            assertEquals(1, server.opens.size, "${server.opens}")
            songs.forEach { done(it.id) }
        }

    private suspend fun DownloadFixture.twoSources() =
        item().also { song ->
            install(server.plugin("jetty"))
            engine.plugins.order(listOf("quay", "jetty"))
            library.save(listOf(song), true)
            linkedSource(song, Source("jetty", "second"))
        }

    @Test
    fun `not found at the first plugin still tries the second source`() = downloadsTest {
        val song = twoSources()
        server.resolve = { if (it == song.title) 404 else 200 }
        downloads.start(song)
        done(song.id)
        assertEquals(listOf(song.title, "second"), server.opens)
        onlyFile(original("second"))
    }

    @Test
    fun `only permanent failures across both plugins end the first attempt`() = downloadsTest {
        val song = twoSources()
        server.resolve = { if (it == song.title) 404 else 410 }
        val start = now
        downloads.start(song)
        val problem = status(song.id, DownloadStatus.FAILED).problem
        assertTrue(problem == Problem.NOT_FOUND || problem == Problem.UNAVAILABLE)
        assertEquals(listOf(song.title, "second"), server.opens)
        assertEquals(start, now)
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun `a missing second source cannot hide a transient first failure`() = downloadsTest {
        val song = twoSources()
        server.resolve = {
            when {
                it == "second" -> 404
                server.opens.size == 1 -> 500
                else -> 200
            }
        }
        downloads.start(song)
        done(song.id)
        assertEquals(listOf(song.title, "second", song.title), server.opens)
        onlyFile(original(song.title))
    }
}
