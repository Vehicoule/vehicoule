package org.vehicoule.engine.sharing

import app.cash.sqldelight.db.QueryResult
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Parent
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.Writing
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.localEngine
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp

internal const val LinkStart = "https://vehicoule.github.io/#1"

/** A device with its own library. Each [run] is one start of the app. */
internal class Phone {
    val folder: File = Files.createTempDirectory("vehicoule-phone").toFile()
    val http = FakeHttp()
    val folders = FakeFolders()
    val downloads = DiskFiles(File(folder, "downloads"))
    val backups = FragileFiles(DiskFiles(File(folder, "backups")))
    val library = File(folder, "library.db")

    suspend fun run(timeoutMs: Long = 15_000, block: suspend LocalEngine.(FakeSound) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(timeoutMs) {
                val sound = FakeSound(autoStart = true)
                val device = Device(http, FakeNetwork(), folders, downloads, sound, backups)
                val engine = localEngine(folder, device, scope)
                engine.restored()
                engine.block(sound)
                engine.flush()
            }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    fun close() {
        folder.deleteRecursively()
    }

    /** Behind the back of the engine, for what no part of it writes yet. */
    fun sql(statement: String, vararg values: Any?) {
        SqliteDriver(library.path) {}
            .use { driver ->
                driver.execute(null, "PRAGMA busy_timeout = 5000", 0)
                driver.execute(null, "PRAGMA foreign_keys = ON", 0)
                driver.execute(null, statement, values.size) {
                    values.forEachIndexed { i, value ->
                        when (value) {
                            null -> bindString(i, null)
                            is String -> bindString(i, value)
                            is Number -> bindLong(i, value.toLong())
                            else -> error("not expected: $value")
                        }
                    }
                }
            }
    }

    /** The first column of each row, as text. */
    fun rows(query: String): List<String> = rowsOf(library, query)

    fun dump(): Map<String, List<String>> = dumpOf(library)
}

internal fun rowsOf(library: File, query: String): List<String> =
    SqliteDriver(library.path) {}.use { it.rows(query) }

private fun SqliteDriver.rows(query: String): List<String> =
    executeQuery(
            null,
            query,
            { cursor ->
                val rows = mutableListOf<String>()
                while (cursor.next().value) rows += cursor.getString(0).orEmpty()
                QueryResult.Value(rows)
            },
            0,
        )
        .value

/** Every column of every row of every table, the search index included. */
internal fun dumpOf(library: File): Map<String, List<String>> =
    SqliteDriver(library.path) {}
        .use { driver ->
            driver
                .rows(
                    "SELECT name FROM sqlite_master WHERE type = 'table' " +
                        "AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'item_search_%'",
                )
                .associateWith { table ->
                    val columns =
                        driver.rows("SELECT name FROM pragma_table_info('$table')").joinToString(
                            " || ' ' || ",
                        ) {
                            "'$it=' || quote(\"$it\")"
                        }
                    driver.rows("SELECT $columns FROM \"$table\"").sorted()
                }
        }

/** Says which rows differ, not two whole libraries. */
internal fun assertSameContent(
    before: Map<String, List<String>>,
    after: Map<String, List<String>>,
    message: String = "",
    except: Set<String> = emptySet(),
) {
    fun changes(from: Map<String, List<String>>, to: Map<String, List<String>>) =
        from.keys
            .minus(except)
            .associateWith { from.getValue(it) - to[it].orEmpty().toSet() }
            .filterValues { it.isNotEmpty() }
    val nothing = emptyMap<String, List<String>>()
    assertEquals(nothing to nothing, changes(before, after) to changes(after, before), message)
    // The same row twice.
    assertEquals(before - except, after - except, message)
}

/** The app's own folder, where every step can fail and the power can be cut. */
internal class FragileFiles(private val inner: OwnFiles) : OwnFiles by inner {
    /** Called before each step, which it stops by throwing. */
    var onStep: (step: String) -> Unit = {}

    /** From this step on nothing works any more, and a write stops half way. */
    var cutAt: Int? = null
    var steps = 0
        private set

    val isCut: Boolean
        get() = cutAt?.let { steps > it } == true

    fun heal() {
        onStep = {}
        cutAt = null
        steps = 0
    }

    private fun step(name: String) {
        steps++
        if (isCut) throw IOException("the power was cut")
        onStep(name)
    }

    override suspend fun list(): Map<String, Long> {
        step("list")
        return inner.list()
    }

    override suspend fun read(name: String): ByteArray? {
        step("read")
        return inner.read(name)
    }

    override suspend fun write(name: String, from: Long): Writing {
        step("open")
        val writing = inner.write(name, from)
        return object : Writing by writing {
            override suspend fun write(bytes: ByteArray) {
                try {
                    step("write")
                } catch (e: Exception) {
                    writing.write(bytes.copyOf(bytes.size / 2))
                    throw e
                }
                writing.write(bytes)
            }

            override suspend fun sync() {
                step("sync")
                writing.sync()
            }
        }
    }

    override suspend fun rename(from: String, to: String) {
        step("rename")
        inner.rename(from, to)
    }

    override suspend fun delete(name: String) {
        step("delete")
        inner.delete(name)
    }
}

internal fun <T> Answer<T>.ok(): T = assertIs<Answer.Ok<T>>(this).value

internal suspend fun LocalEngine.install(code: String) {
    val read = plugins.read(code.encodeToByteArray()).ok()
    assertEquals(Answer.Ok(Unit), plugins.install(read))
}

/** What the other person gets, whatever form it took. */
internal suspend fun LocalEngine.receive(shared: Shared): Received =
    when (shared) {
        is Shared.Link -> library.receive(shared.url).ok()
        is Shared.File -> library.receive(shared.bytes).ok()
    }

/** Only what a description can say: no ID, no cover, no place to open it. */
internal fun Item.described() =
    copy(
        id = ItemId(""),
        creators = creators.map { it.copy(person = null, source = null) },
        parent = parent?.let { Parent(it.title) },
        cover = null,
        explicit = null,
        source = null,
    )

internal fun deflated(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    DeflaterOutputStream(out, Deflater(9, true)).use { it.write(bytes) }
    return out.toByteArray()
}

internal fun linkOf(json: String) = linkOf(json.encodeToByteArray())

internal fun linkOf(json: ByteArray) = linkOfDeflated(deflated(json))

internal fun linkOfDeflated(bytes: ByteArray) =
    LinkStart + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** The JSON inside. */
internal fun Shared.text(): String =
    when (this) {
        is Shared.Link -> {
            assertEquals(LinkStart, url.take(LinkStart.length))
            inflated(Base64.getUrlDecoder().decode(url.drop(LinkStart.length)))
        }
        // Compressed or not, the rules only say what it holds.
        is Shared.File ->
            if (bytes.first() == '{'.code.toByte()) bytes.decodeToString() else inflated(bytes)
    }

private fun inflated(bytes: ByteArray) =
    InflaterInputStream(ByteArrayInputStream(bytes), Inflater(true)).readBytes().decodeToString()

/** What [block] asked of the memory, on every thread, given back or not. */
internal suspend fun allocated(block: suspend () -> Unit): Long {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val before = threads.totalThreadAllocatedBytes
    block()
    return threads.totalThreadAllocatedBytes - before
}
