package org.vehicoule.engine.downloads

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.localEngine
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp

class StartupRecoveryTest {
    @Test
    fun `a successful restart cleans only unknown files and continues a running item`() =
        downloadsTest {
            val kept = item("anchor")
            val song = item()
            downloads.start(kept)
            done(kept.id)
            val gate = files.stopAt(Step.WRITTEN)
            downloads.start(song)
            gate.reached.await()
            kill(gate)
            val extra = listOf("lost", "abandoned.part", "cover-" + "0".repeat(64))
            for (name in extra) disk.write(name).use { it.write(byteArrayOf(21)) }
            assertEquals(5, disk.list().size)
            boot()
            done(song.id)
            done(kept.id)
            storage(2L * original(song.title).size)
            contents(listOf(original(kept.title), original(song.title)))
            assertEquals(1, server.calls.count { it.key == kept.title })
        }

    @Test
    fun `when the database cannot open the folder is left alone`() =
        runTest(timeout = 5.seconds) {
            val folder = Files.createTempDirectory("download-bad-library").toFile()
            val files = TestDisk(DiskFiles(File(folder, "downloads")))
            val failed = CompletableDeferred<Throwable>()
            val job = SupervisorJob()
            val scope =
                CoroutineScope(
                    coroutineContext +
                        job +
                        CoroutineExceptionHandler { _, error -> failed.complete(error) },
                )
            try {
                val bytes = original("precious")
                files.disk.write("precious.part").use { it.write(bytes) }
                // An existing directory cannot be opened as a SQLite file.
                assertTrue(File(folder, "library.db").mkdir())
                val device = Device(FakeHttp(), FakeNetwork(), FakeFolders(), files, FakeSound())
                localEngine(folder, device, scope)
                val error = failed.await()
                assertEquals("SQLiteException", error.javaClass.simpleName, error.toString())
                job.cancelAndJoin()
                assertTrue(Step.DELETE !in files.steps)
                assertContentEquals(bytes, files.disk.read("precious.part"))
            } finally {
                job.cancelAndJoin()
                folder.deleteRecursively()
            }
        }
}
