package org.vehicoule.engine.downloads

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe
import org.vehicoule.engine.makeList

class ProgressAndStatesTest {
    @Test
    fun `two simultaneous transfers and only two even when more are waiting`() = downloadsTest {
        val songs = (1..5).map { item("wave-$it") }
        val gates = songs.associate { it.title to Gate() }
        server.respond = { call ->
            Response(original(call.key), beforeRead = { gates.getValue(call.key).stop() })
        }
        val list = library.makeList(Universe.MUSIC, "Waves", songs)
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
        val group = status(list, DownloadStatus.RUNNING)
        assertEquals(0 to 5, group.done to group.count)
        gates.getValue(active.first().title).release()
        done(active.first().id)
        downloads.states.first { it[list]?.done == 1 }
        downloads.states.first { map ->
            songs.count { map[it.id]?.status == DownloadStatus.RUNNING } >= 2
        }
        assertEquals(2, songs.count { states[it.id]?.status == DownloadStatus.RUNNING })
        for (gate in gates.values) gate.release()
        done(list)
        contents(songs.map { original(it.title) })
    }

    @Test
    fun `steady progress commits nothing to the database`() = downloadsTest {
        val film = item("pier", Kind.FILM)
        val bytes = original("frames", 160 * 65536)
        val start = Gate()
        val end = Gate()
        server.assets = { listOf(Asset(it, "media", "video/mp4")) }
        server.respond = {
            Response(
                bytes,
                chunk = 65536,
                beforeRead = { at ->
                    if (at == 2 * 65536) start.stop()
                    delay(500)
                    if (at == bytes.size - 65536) end.stop()
                },
            )
        }
        downloads.start(film)
        start.reached.await()
        drainCommands()
        reader().use { reader ->
            val ready =
                reader.singleValue(
                    "SELECT status FROM download JOIN download_file USING(item_id) WHERE etag IS NOT NULL",
                )
            assertEquals("running", ready)
            // Compare on one connection: a checkpoint can reuse the same WAL space.
            val version = reader.singleValue("PRAGMA data_version")
            start.release()
            end.reached.await()
            drainCommands()
            assertEquals(version, reader.singleValue("PRAGMA data_version"))
        }
        end.release()
        done(film.id)
        onlyFile(bytes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `progress is visible and throttled even with a flood of chunks`() = downloadsTest {
        val song = item()
        val bytes = original("progress", 64 * 1024 * 160)
        val samples = CopyOnWriteArrayList<Pair<Long, Long>>()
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
            observer.cancelAndJoin()
            assertTrue(samples.size >= 2, samples.toString())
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
    fun `one failed member prevents a finished list`() = downloadsTest {
        val a = item()
        val b = item("missing")
        server.resolve = { if (it == b.title) 404 else 200 }
        val list = library.makeList(Universe.MUSIC, "Mixed", listOf(a, b))
        downloads.startList(list)
        done(a.id)
        status(b.id, DownloadStatus.FAILED)
        status(list, DownloadStatus.FAILED)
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
        val list = library.makeList(Universe.MUSIC, "Keels", listOf(a, b))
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
        assertEquals(2 to 2, finished.done to finished.count)
        assertEquals(2 * size, finished.bytes)
        assertEquals(finished.bytes, finished.totalBytes)
        storage(2 * size)
    }
}
