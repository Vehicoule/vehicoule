package org.vehicoule.engine.downloads

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.vehicoule.api.DownloadStatus

class PowerLossTest {
    @Test
    fun `a kill after a partial write keeps the strong validator across a fresh open`() =
        downloadsTest {
            val song = item()
            val gate = files.stopAt(Step.WRITTEN)
            downloads.start(song)
            gate.reached.await()
            val (part, bytes) = disk.list().entries.single()
            assertTrue(part.endsWith(".part"))
            assertTrue(bytes in 1L until original(song.title).size.toLong())
            restart(gate)
            done(song.id)
            assertEquals(listOf("bytes=0-", "bytes=$bytes-"), server.calls.map { it.range })
            assertEquals(TAG, server.calls.last().validator)
            assertNotEquals(server.calls.first().request.url, server.calls.last().request.url)
            onlyFile(original(song.title))
        }

    @Test fun `a kill after the last byte but before sync is recoverable`() = recover(Step.WRITTEN)

    @Test fun `a kill after sync before checking size is recoverable`() = recover(Step.SYNCED)

    @Test fun `a kill before reading the hash is recoverable`() = recover(Step.HASHING)

    @Test
    fun `a kill after hashing before saving the digest is recoverable`() = recover(Step.HASHED)

    @Test fun `a kill just before rename is recoverable`() = recover(Step.RENAMING)

    @Test fun `a kill after rename before done is recoverable`() = recover(Step.RENAMED)

    @Test
    fun `a changed file between rename and done cannot pass on size alone`() =
        recover(Step.RENAMED, corrupt = true)

    private fun recover(at: Step, corrupt: Boolean = false) = downloadsTest {
        val song = item()
        val bytes = original("whole", 803)
        server.respond = { Response(bytes) }
        val gate = files.stopAt(at)
        downloads.start(song)
        gate.reached.await()
        assertNotEquals(DownloadStatus.DONE, states[song.id]?.status)
        val name = disk.list().keys.single()
        assertEquals(at != Step.RENAMED, name.endsWith(".part"))
        assertContentEquals(bytes, disk.read(name))
        if (at == Step.RENAMING) {
            val digest = reader().use { it.singleValue("SELECT sha256 FROM download_file") }
            assertEquals(disk.sha256(name), digest)
        }
        kill(gate)
        if (corrupt) disk.write(name).use { it.write(original("damaged", bytes.size)) }
        val final = File(disk.location(name.removeSuffix(".part")))
        boot { rows ->
            if (rows[song.id]?.status == DownloadStatus.DONE)
                assertContentEquals(bytes, final.readBytes())
        }
        done(song.id)
        onlyFile(bytes)
        if (corrupt) assertTrue(server.calls.size >= 2)
    }

    @Test
    fun `sync and digest precede rename and the name never comes from the plugin`() =
        downloadsTest {
            val song = item("unsafe_title")
            server.assets = { listOf(Asset("private_word")) }
            downloads.start(song)
            done(song.id)
            val name = onlyFile(original("private_word"))
            assertFalse(name.contains("private_word") || name.contains("unsafe_title"))
            val order = files.steps
            assertTrue(order.lastIndexOf(Step.WRITTEN) in 0 until order.indexOf(Step.SYNCED))
            assertTrue(order.indexOf(Step.SYNCED) < order.indexOf(Step.HASHING))
            assertTrue(order.indexOf(Step.HASHED) in 0 until order.indexOf(Step.RENAMED))
        }

    @Test
    fun `colliding titles and hostile source IDs have distinct stable names`() = downloadsTest {
        val a = item("dock/track").copy(title = "Needle")
        val b = item("dock_track").copy(title = "Needle")
        val c = item("../outside").copy(title = "Needle")
        val songs = listOf(a, b, c)
        for (song in songs) {
            downloads.start(song)
            done(song.id)
        }
        val names = disk.list().keys
        assertEquals(3, names.size)
        assertTrue(names.none { "dock" in it || "outside" in it || "Needle" in it || ".." in it })
        val expected = listOf("dock%2Ftrack", "dock_track", "..%2Foutside").map { original(it) }
        contents(expected)
        downloads.remove(songs.map { it.id }.toSet())
        gone(songs.map { it.id }.toSet())
        storage(0)
        for (song in songs.reversed()) {
            downloads.start(song)
            done(song.id)
        }
        assertEquals(names, disk.list().keys)
        contents(expected)
    }

    @Test
    fun `a short file on disk after sync cannot be published even when the network was complete`() =
        downloadsTest {
            val song = item()
            val gate = files.stopAt(Step.SYNCED)
            downloads.start(song)
            gate.reached.await()
            val part = disk.list().keys.single()
            disk.write(part, from = 31).use { it.sync() }
            gate.release()
            done(song.id)
            onlyFile(original(song.title))
            assertTrue(server.calls.size > 1)
        }

    @Test
    fun `a missing or truncated done file has to be fetched again`() {
        for (missing in listOf(true, false)) downloadsTest {
            val song = item()
            val expected = original(song.title)
            downloads.start(song)
            done(song.id)
            val name = onlyFile(expected)
            kill()
            if (missing) disk.delete(name) else disk.write(name).use { it.write(byteArrayOf(42)) }
            boot { rows ->
                if (rows[song.id]?.status == DownloadStatus.DONE)
                    assertContentEquals(expected, File(disk.location(name)).readBytes())
            }
            done(song.id)
            assertEquals(2, server.calls.size)
            onlyFile(expected)
        }
    }
}
