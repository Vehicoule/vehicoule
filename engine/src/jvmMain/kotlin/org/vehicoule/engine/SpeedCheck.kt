package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.Locale

private const val SONGS = 20_000

/** What `ARCHITECTURE.md` measures without a screen, on a library made here and thrown away. */
fun speedChecks(folder: File): Map<String, suspend () -> String> =
    mapOf("$SONGS songs" to { measureLibrary(folder) })

private suspend fun measureLibrary(parent: File): String {
    val folder = Files.createTempDirectory(parent.toPath(), "speed").toFile()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val databases = listOf("old", "new").map { Database(File(folder, "$it.db").path) }
    try {
        val old = emptyDevice(folder, databases[0], scope)
        old.library.save(List(SONGS, ::song), true)
        val keys = "amber song 1999".let { text -> text.indices.map { text.take(it + 1) } }
        val key = keys.map { measureTime { old.library.search(it, Universe.MUSIC, limit = 20) } }
        val saving = scope.async { old.settings.backup() }
        val whileSaving = searchesDuring(old, saving)
        val backup = saving.await()

        val new = emptyDevice(folder, databases[1], scope)
        val restored = measureTime { check(new.settings.restore(backup) == Answer.Ok(Unit)) }
        val scanning = scope.async { measureTime { new.library.addFolder("/m", "M") } }
        val whileScanning = searchesDuring(new, scanning)
        val scanned = scanning.await()
        return "a key ${key.halfAndMost()}; during a backup $whileSaving; during a scan $whileScanning. " +
            "Restored in ${restored.ms()}, then scanned in ${scanned.ms()}"
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            scope.coroutineContext.job.cancelAndJoin()
            databases.forEach { it.close() }
            folder.deleteRecursively()
        }
    }
}

private fun Duration.ms() = toString(DurationUnit.MILLISECONDS)

private fun List<Duration>.halfAndMost() =
    if (isEmpty()) "not measured" else "${sorted()[size / 2].ms()}, ${max().ms()} at most"

private suspend fun searchesDuring(engine: LocalEngine, work: Deferred<*>): String {
    val times = mutableListOf<Duration>()
    while (work.isActive) {
        times += measureTime { engine.library.search("song", Universe.MUSIC, limit = 20) }
        delay(50)
    }
    work.await()
    return times.halfAndMost()
}

private fun title(i: Int) = "${if (i % 3 == 0) "Amber" else "Cobalt"} song $i"

private fun artist(i: Int) = "Singer ${i % 500}"

private fun length(i: Int) = 100_000L + i * 10

private fun song(i: Int): Item {
    val source = Source("speed", "$i")
    val creators = listOf(Creator(artist(i)))
    return Item(
        itemId(source),
        Universe.MUSIC,
        Kind.TRACK,
        title(i),
        creators = creators,
        durationMs = length(i),
        source = source,
    )
}

/** Nothing around it, except a folder that holds the same songs. */
private fun emptyDevice(folder: File, database: Database, scope: CoroutineScope): LocalEngine {
    val network =
        object : Network {
            override val connection = MutableStateFlow(Connection.NONE)
        }
    val http =
        object : Http {
            override suspend fun send(request: Request) =
                throw HttpFailed(HttpFailed.Reason.OFFLINE)
        }
    val downloads = DiskFiles(File(folder, "downloads"))
    val backups = DiskFiles(File(folder, "backups"))
    return LocalEngine(
        database,
        Device(http, network, SameSongs, downloads, Silence, backups),
        Ed25519,
        { Locale("en", "US") },
        System::currentTimeMillis,
        scope,
    )
}

private object SameSongs : Folders {
    override suspend fun list(folder: String) =
        Listing(List(SONGS) { FoundFile("$folder/$it", "$it.mp3", folder, 1L + it, 0) }, true)

    override suspend fun tags(file: FoundFile): Tags {
        val i = file.location.substringAfterLast('/').toInt()
        return Tags(title(i), artist(i), durationMs = length(i))
    }

    override suspend fun cover(file: FoundFile) = null

    override fun contains(outer: String, inner: String) = false
}

private object Silence : Sound {
    override val events = emptyFlow<SoundEvent>()

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) = Unit

    override fun prepare(load: Long, media: Media?) = Unit

    override fun skip(load: Long) = Unit

    override fun play() = Unit

    override fun pause() = Unit

    override fun seek(seek: Long, positionMs: Long) = Unit

    override fun stop() = Unit
}
