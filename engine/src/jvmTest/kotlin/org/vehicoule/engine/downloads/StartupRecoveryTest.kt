package org.vehicoule.engine.downloads

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Cover
import org.vehicoule.engine.Database
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.Ed25519
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.sha256Hex

class StartupRecoveryTest {
    @Test
    fun `cleanup never deletes a safety copy or one still being written`() = downloadsTest {
        val copy = "backup-100-1.json.gz"
        val pending = "backup-pending.tmp"
        val bytes = original("library", 51)
        kill()
        disk.write(copy).use { it.write(bytes) }
        boot()
        storage(51)
        val song = item()
        downloads.start(song)
        done(song.id)
        disk.write(pending).use { it.write(bytes) }
        downloads.remove(setOf(song.id))
        storage(102)
        assertContentEquals(bytes, disk.read(copy))
        assertContentEquals(bytes, disk.read(pending))
    }

    @Test
    fun `a successful restart cleans only unknown files and continues a running item`() =
        downloadsTest {
            val address = "$SITE/kept-cover"
            val name = "cover-" + sha256Hex(address.encodeToByteArray())
            val image = original("kept", 291)
            server.http.routeBytes(address, image)
            val kept = item("anchor").copy(cover = Cover(address))
            val song = item()
            downloads.start(kept)
            done(kept.id)
            assertContentEquals(image, disk.read(name))
            val gate = files.stopAt(Step.WRITTEN)
            downloads.start(song)
            gate.reached.await()
            kill(gate)
            val extra = listOf("lost", "abandoned.part", "cover-" + "0".repeat(64))
            for (orphan in extra) disk.write(orphan).use { it.write(byteArrayOf(21)) }
            assertEquals(6, disk.list().size)
            server.http.routeText(address, "", 404)
            boot()
            done(song.id)
            done(kept.id)
            storage(2L * original(song.title).size + image.size)
            assertContentEquals(image, disk.read(name))
            assertTrue(extra.none { it in disk.list() })
            contents(listOf(original(kept.title), original(song.title), image))
            assertEquals(1, server.calls.count { it.key == kept.title })
        }

    @Test
    fun `when the database cannot open the folder is left alone`() =
        runTest(timeout = 5.seconds) {
            val folder = Files.createTempDirectory("download-bad-library").toFile()
            val disk = TestDisk(DiskFiles(File(folder, "downloads")))
            val bytes = original("precious")
            // Keep the listing on the test dispatcher. TestDisk records DELETE before IO.
            val files =
                object : OwnFiles by disk {
                    override suspend fun list() = mapOf("precious.part" to bytes.size.toLong())
                }
            val database = Database(File(folder, "library.db").path)
            val dispatcher = DownloadDispatcher(StandardTestDispatcher(testScheduler))
            val errors = CopyOnWriteArrayList<Throwable>()
            val job = SupervisorJob()
            val scope =
                CoroutineScope(
                    coroutineContext +
                        job +
                        dispatcher +
                        CoroutineExceptionHandler { _, error -> errors += error },
                )
            try {
                disk.disk.write("precious.part").use { it.write(bytes) }
                // An existing directory cannot be opened as a SQLite file.
                assertTrue(File(folder, "library.db").mkdir())
                val device = Device(FakeHttp(), FakeNetwork(), FakeFolders(), files, FakeSound())
                LocalEngine(database, device, Ed25519, { Locale("en", "US") }, { 0L }, scope)
                // Wait behind all startup reads on the single database dispatcher, including
                // those issued after an earlier subsystem has already failed.
                dispatcher.drain { database.close() }
                assertTrue(errors.isNotEmpty())
                for (error in errors) {
                    assertEquals("SQLiteException", error.javaClass.simpleName, error.toString())
                }
                assertTrue(Step.DELETE !in disk.steps)
                assertContentEquals(bytes, disk.disk.read("precious.part"))
            } finally {
                job.cancelAndJoin()
                database.close()
                folder.deleteRecursively()
            }
        }
}
