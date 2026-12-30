package org.vehicoule.engine.downloads

import java.io.File
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Creator
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.localEngine
import org.vehicoule.engine.playback.FakeSound

internal fun item(key: String = "reed", kind: Kind = Kind.TRACK): Item {
    val universe =
        when (kind) {
            Kind.FILM,
            Kind.SERIES,
            Kind.EPISODE -> Universe.VIDEO
            Kind.BOOK -> Universe.BOOKS
            else -> Universe.MUSIC
        }
    return Item(
        ItemId("local-$key"),
        universe,
        kind,
        key,
        creators = listOf(Creator("Bay Glass")),
        durationMs = 120_000L,
        source = Source("quay", key),
    )
}

// Advance delay() with the test. Keep withTimeout on real time while QuickJS runs on IO.
@OptIn(InternalCoroutinesApi::class)
private class DownloadDispatcher(private val clock: TestDispatcher) : CoroutineDispatcher(), Delay {
    override fun dispatch(context: CoroutineContext, block: Runnable) =
        clock.dispatch(context, block)

    override fun scheduleResumeAfterDelay(
        timeMillis: Long,
        continuation: CancellableContinuation<Unit>,
    ) = clock.scheduleResumeAfterDelay(timeMillis, continuation)
}

internal fun downloadsTest(block: suspend DownloadFixture.() -> Unit) =
    runTest(timeout = 10.seconds) {
        withContext(DownloadDispatcher(StandardTestDispatcher(testScheduler))) {
            val fixture = DownloadFixture(this, testScheduler)
            try {
                fixture.boot()
                fixture.install()
                fixture.block()
            } finally {
                withContext(NonCancellable) { fixture.close() }
            }
        }
    }

@OptIn(ExperimentalCoroutinesApi::class)
internal class DownloadFixture(val test: CoroutineScope, val clock: TestCoroutineScheduler) {
    private val folder = Files.createTempDirectory("download-test").toFile()
    val disk = DiskFiles(File(folder, "downloads"))
    val files = TestDisk(disk)
    val network = FakeNetwork()
    val server = FileServer { clock.currentTime }
    lateinit var engine: LocalEngine
    lateinit var sound: FakeSound
    private lateinit var lifetime: Job

    val now
        get() = clock.currentTime

    val downloads
        get() = engine.downloads

    val library
        get() = engine.library

    val states
        get() = downloads.states.value

    suspend fun boot(observe: ((Map<ItemId, Download>) -> Unit)? = null) {
        lifetime = Job(test.coroutineContext.job)
        sound = FakeSound(autoStart = true)
        val device = Device(server.http, network, FakeFolders(), files, sound)
        val scope = CoroutineScope(test.coroutineContext + lifetime)
        engine = localEngine(folder, device, scope)
        if (observe != null)
            scope.launch(UnconfinedTestDispatcher(clock)) {
                downloads.states.collect { observe(it) }
            }
        engine.restored()
    }

    suspend fun install() {
        val read = engine.plugins.read(server.plugin.encodeToByteArray())
        val plugin = assertIs<Answer.Ok<AvailablePlugin>>(read).value
        assertEquals(Answer.Ok(Unit), engine.plugins.install(plugin))
    }

    suspend fun kill(gate: Gate? = null) {
        files.powered = false
        lifetime.cancel()
        gate?.release()
        lifetime.join()
        files.intercept = {}
        files.powered = true
    }

    suspend fun restart(gate: Gate? = null) {
        kill(gate)
        boot()
    }

    suspend fun close() {
        if (::lifetime.isInitialized) lifetime.cancelAndJoin()
        folder.deleteRecursively()
    }

    suspend fun status(id: ItemId, expected: DownloadStatus): Download =
        downloads.states.first { it[id]?.status == expected }.getValue(id)

    suspend fun done(id: ItemId) = status(id, DownloadStatus.DONE)

    suspend fun gone(ids: Set<ItemId>) {
        downloads.states.first { map -> ids.none { it in map } }
    }

    suspend fun limit(bytes: Long?) {
        engine.settings.run { set(values.value.copy(downloadLimitBytes = bytes)) }
    }

    // Observe writes from outside. The downloads live in their own subdirectory.
    fun libraryFileSizes() =
        folder.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.length() }

    suspend fun storage(bytes: Long) {
        downloads.storage.first { it.usedBytes == bytes && it.freeBytes == files.free }
        assertEquals(bytes, disk.list().values.sum())
    }

    suspend fun onlyFile(expected: ByteArray): String {
        val name = disk.list().keys.single()
        assertTrue(!name.endsWith(".part"), name)
        assertContentEquals(expected, disk.read(name), name)
        return name
    }

    suspend fun contents(expected: List<ByteArray>) {
        val names = disk.list().keys
        assertEquals(expected.size, names.size, names.toString())
        val remaining = expected.toMutableList()
        for (name in names) {
            assertTrue(!name.endsWith(".part"), name)
            val actual = disk.read(name)
            val index = remaining.indexOfFirst { it.contentEquals(actual) }
            assertTrue(index >= 0, "Unexpected bytes in $name")
            remaining.removeAt(index)
        }
    }
}
