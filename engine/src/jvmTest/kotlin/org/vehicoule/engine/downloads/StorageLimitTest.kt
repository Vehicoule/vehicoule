package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.Cover
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.DiskFull
import org.vehicoule.engine.makeList

class StorageLimitTest {
    @Test
    fun `the cover counts and a higher limit wakes all without evicting anything`() =
        downloadsTest {
            val address = "$SITE/sky"
            val image = original("sky", 1024)
            server.http.routeBytes(address, image)
            val kept = item().copy(cover = Cover(address))
            val size = original(kept.title).size.toLong()
            downloads.start(kept)
            done(kept.id)
            storage(size + image.size)
            val before = disk.list().keys.associateWith { disk.read(it) }
            assertEquals(2, before.size)
            limit(2 * size + image.size - 1)
            val waiting = listOf(item("one"), item("two"), item("three"), item("four"))
            val big = waiting.take(2)
            val small = waiting.drop(2)
            val gates = big.associate { it.title to Gate() }
            val bodies = waiting.associate {
                it.title to original(it.title, if (it in big) size.toInt() else 100)
            }
            server.respond = { call ->
                gates[call.key]?.stop()
                Response(bodies.getValue(call.key))
            }
            val list = library.makeList(Universe.MUSIC, "Low", big)
            files.steps.clear()
            downloads.startList(list)
            for (gate in gates.values) gate.reached.await()
            for (song in small) downloads.start(song)
            downloads.states.first { rows ->
                small.all { rows[it.id]?.status == DownloadStatus.WAITING }
            }
            for (gate in gates.values) gate.release()
            downloads.states.first { rows ->
                waiting.all {
                    rows[it.id]?.status == DownloadStatus.PAUSED &&
                        rows[it.id]?.problem == Problem.NO_SPACE
                }
            }
            assertTrue(small.none { song -> server.calls.any { it.key == song.title } })
            assertTrue(Step.WRITE !in files.steps)
            assertTrue(Step.DELETE !in files.steps)
            assertEquals(DownloadStatus.DONE, states[kept.id]?.status)
            for ((name, bytes) in before) assertContentEquals(bytes, disk.read(name))
            limit(6 * size)
            done(list)
            for (song in small) done(song.id)
            storage(size + image.size + bodies.values.sumOf { it.size })
            contents(bodies.values.toList() + listOf(original(kept.title), image))
        }

    @Test
    fun `an announced file too large is never read even on an empty disk`() = downloadsTest {
        val song = item()
        val bytes = original(song.title)
        var reads = 0
        limit(bytes.size - 1L)
        server.respond = { Response(bytes, beforeRead = { reads++ }) }
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        assertEquals(0, reads)
        assertTrue(Step.WRITE !in files.steps)
        limit(null)
        done(song.id)
        onlyFile(bytes)
    }

    @Test
    fun `a size from the plugin prevents starting an oversized file`() = downloadsTest {
        val song = item()
        server.assets = { listOf(Asset(it, bytes = 50000)) }
        limit(40000)
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        assertTrue(server.calls.isEmpty())
        assertTrue(Step.WRITE !in files.steps)
    }

    @Test
    fun `the free disk reserve applies even without a configured limit`() = downloadsTest {
        val song = item()
        files.free = 199_999_999L
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        assertTrue(Step.WRITE !in files.steps)
        files.free = 400_000_000L
        downloads.resume(setOf(song.id))
        done(song.id)
        onlyFile(original(song.title))
        storage(original(song.title).size.toLong())
    }

    @Test
    fun `the full announced size must fit above the disk reserve`() = downloadsTest {
        val song = item()
        files.free = 210_000_000L
        server.respond = {
            Response(ByteArray(11_000_000), beforeRead = { error("Read into the reserve") })
        }
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        assertTrue(Step.WRITE !in files.steps)
    }

    @Test
    fun `disk full preserves previous files and the partial bytes for resume`() = downloadsTest {
        val kept = item("permanent")
        downloads.start(kept)
        done(kept.id)
        val name = onlyFile(original(kept.title))
        var writes = 0
        files.intercept = { if (it == Step.WRITE && ++writes == 2) throw DiskFull() }
        val song = item()
        downloads.start(song)
        assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
        assertContentEquals(original(kept.title), disk.read(name))
        val part = disk.list().keys.single { it.endsWith(".part") }
        assertContentEquals(original(song.title).copyOf(CHUNK), disk.read(part))
        storage(original(kept.title).size.toLong() + CHUNK)
        files.intercept = {}
        downloads.resume(setOf(song.id))
        done(song.id)
        assertEquals(CHUNK, server.calls.last().offset)
        contents(listOf(original(kept.title), original(song.title)))
    }

    @Test
    fun `an unannounced body stops at the limit and leaves the existing file intact`() =
        downloadsTest {
            val kept = item("shingle")
            val song = item()
            downloads.start(kept)
            done(kept.id)
            val name = onlyFile(original(kept.title))
            val cap = original(kept.title).size.toLong() + CHUNK + 17
            limit(cap)
            server.respond = {
                Response(original(it.key), ignoreRange = true, announceLength = false)
            }
            downloads.start(song)
            assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
            assertContentEquals(original(kept.title), disk.read(name))
            val sizes = disk.list()
            assertTrue(sizes.values.sum() <= cap)
            val part = sizes.keys.single { it.endsWith(".part") }
            val count = sizes.getValue(part).toInt()
            assertTrue(count >= CHUNK)
            assertContentEquals(original(song.title).copyOf(count), disk.read(part))
            limit(null)
            done(song.id)
            contents(listOf(original(kept.title), original(song.title)))
        }

    @Test
    fun `a paused prefix also counts against the limit of another item`() = downloadsTest {
        val a = item()
        val b = item("jetty")
        val gate = Gate()
        server.respond = { call ->
            Response(
                original(call.key),
                beforeRead = { if (call.key == a.title && it == CHUNK) gate.stop() },
            )
        }
        downloads.start(a)
        gate.reached.await()
        downloads.pause(setOf(a.id))
        status(a.id, DownloadStatus.PAUSED)
        gate.release()
        storage(CHUNK.toLong())
        limit(original(b.title).size.toLong() + CHUNK - 1)
        downloads.start(b)
        assertEquals(Problem.NO_SPACE, status(b.id, DownloadStatus.PAUSED).problem)
        val part = disk.list().filterValues { it > 0 }.keys.single { it.endsWith(".part") }
        assertContentEquals(original(a.title).copyOf(CHUNK), disk.read(part))
    }

    @Test
    fun `another app consuming space stops a large transfer before the next megabyte`() =
        downloadsTest {
            val song = item()
            val chunk = 1024 * 1024
            val bytes = original("large", 3 * chunk)
            server.respond = {
                Response(
                    bytes,
                    chunk = chunk,
                    beforeRead = { if (it == chunk) files.free = 199_000_000 },
                )
            }
            downloads.start(song)
            assertEquals(Problem.NO_SPACE, status(song.id, DownloadStatus.PAUSED).problem)
            storage(chunk.toLong())
            files.free = 400_000_000
            server.respond = { Response(bytes) }
            downloads.resume(setOf(song.id))
            done(song.id)
            onlyFile(bytes)
        }

    @Test
    fun `a lower limit pauses waiting work even while offline and keeps existing files`() =
        downloadsTest {
            val kept = item()
            val next = item("waiting")
            downloads.start(kept)
            done(kept.id)
            network.connection.value = Connection.NONE
            downloads.start(next)
            status(next.id, DownloadStatus.WAITING)
            limit(1)
            assertEquals(Problem.NO_SPACE, status(next.id, DownloadStatus.PAUSED).problem)
            onlyFile(original(kept.title))
            limit(null)
            status(next.id, DownloadStatus.WAITING)
        }

    @Test
    fun `two growing files and their shared cover fit exactly once`() = downloadsTest {
        val picture = "$SITE/shared"
        val image = original("art", 1200)
        server.http.routeBytes(picture, image)
        val songs = listOf(item("first"), item("second")).map { it.copy(cover = Cover(picture)) }
        val cap = songs.sumOf { original(it.title).size.toLong() } + image.size
        limit(cap)
        val gates = songs.associate { it.title to Gate() }
        server.respond = { call ->
            Response(
                original(call.key),
                beforeRead = { if (it == CHUNK) gates.getValue(call.key).stop() },
            )
        }
        val list = library.makeList(Universe.MUSIC, "Pair", songs)
        downloads.startList(list)
        for (gate in gates.values) gate.reached.await()
        storage(2L * CHUNK + image.size)
        gates.values.forEach { it.release() }
        done(list)
        storage(cap)
        assertEquals(1, server.http.requests.count { it.url == picture })
        downloads.remove(setOf(list))
        storage(0)
    }
}
