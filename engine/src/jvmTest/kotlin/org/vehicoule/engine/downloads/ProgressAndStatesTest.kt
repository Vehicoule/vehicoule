package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe

class ProgressAndStatesTest {
    @Test
    fun `two simultaneous transfers and only two even when more are waiting`() = downloadsTest {
        val songs = (1..5).map { item("wave-$it") }
        val gates = songs.associate { it.title to Gate() }
        server.respond = { call ->
            Response(original(call.key), beforeRead = { gates.getValue(call.key).stop() })
        }
        val list = library.createList(Universe.MUSIC, "Waves", songs)
        downloads.startList(list)
        val rows =
            downloads.states.first { map ->
                songs.all { it.id in map } &&
                    songs.count { map[it.id]?.status == DownloadStatus.RUNNING } >= 2
            }
        val active = songs.filter { rows[it.id]?.status == DownloadStatus.RUNNING }
        assertEquals(2, active.size)
        for (song in active) gates.getValue(song.title).reached.await()
        assertEquals(2, server.calls.size)
        assertEquals(3, songs.count { states[it.id]?.status == DownloadStatus.WAITING })
        gates.getValue(active.first().title).release()
        done(active.first().id)
        downloads.states.first { map ->
            songs.count { map[it.id]?.status == DownloadStatus.RUNNING } >= 2
        }
        assertEquals(2, songs.count { states[it.id]?.status == DownloadStatus.RUNNING })
        for (gate in gates.values) gate.release()
        done(list)
        contents(songs.map { original(it.title) })
    }

    @Test
    fun `steady progress does not grow the database or its journal`() = downloadsTest {
        val film = item("pier", Kind.FILM)
        val bytes = original("frames", 160 * 65536)
        val sizes = mutableListOf<Map<String, Long>>()
        server.assets = { listOf(Asset(it, "media", "video/mp4")) }
        server.respond = {
            Response(
                bytes,
                chunk = 65536,
                beforeRead = { at ->
                    // The status, validator and total are already known here.
                    if (at in 131072 until bytes.size) sizes += libraryFileSizes()
                },
            )
        }
        downloads.start(film)
        done(film.id)
        assertEquals(158, sizes.size)
        assertTrue(sizes.first().isNotEmpty())
        assertEquals(1, sizes.distinct().size, "Library files grew during the transfer")
        onlyFile(bytes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `progress is visible and throttled even with a flood of chunks`() = downloadsTest {
        val song = item()
        val bytes = original("progress", 64 * 1024 * 40)
        val samples = mutableListOf<Pair<Long, Long>>()
        val observer =
            test.launch(UnconfinedTestDispatcher(clock)) {
                downloads.states.collect { map ->
                    val row = map[song.id]
                    if (
                        row?.status == DownloadStatus.RUNNING &&
                            row.bytes in 1L until bytes.size.toLong() &&
                            samples.lastOrNull()?.second != row.bytes
                    )
                        samples += now to row.bytes
                }
            }
        try {
            server.respond = { Response(bytes, chunk = 65536, beforeRead = { delay(25) }) }
            downloads.start(song)
            done(song.id)
            assertTrue(samples.isNotEmpty(), "No running progress")
            assertTrue(
                samples.zipWithNext().all { (a, b) ->
                    b.first - a.first >= 250 && b.second > a.second
                },
                samples.toString(),
            )
            onlyFile(bytes)
        } finally {
            observer.cancel()
        }
    }

    @Test
    fun `the group sums bytes and follows the least advanced member`() = downloadsTest {
        val a = item()
        val b = item("keel")
        val gate = Gate()
        server.respond = { call ->
            Response(
                original(call.key),
                beforeRead = { if (call.key == b.title && it == CHUNK) gate.stop() },
            )
        }
        val list = library.createList(Universe.MUSIC, "Keels", listOf(a, b))
        downloads.startList(list)
        gate.reached.await()
        done(a.id)
        downloads.pause(setOf(b.id))
        status(b.id, DownloadStatus.PAUSED)
        val group = status(list, DownloadStatus.PAUSED)
        assertEquals(setOf(a.id, b.id, list), states.keys)
        val size = original(a.title).size.toLong()
        assertEquals(size + CHUNK, group.bytes)
        assertEquals(2 * size, group.totalBytes)
        storage(size + CHUNK)
        gate.release()
        downloads.resume(setOf(b.id))
        val finished = done(list)
        assertEquals(2 * size, finished.bytes)
        assertEquals(finished.bytes, finished.totalBytes)
        storage(2 * size)
    }
}
