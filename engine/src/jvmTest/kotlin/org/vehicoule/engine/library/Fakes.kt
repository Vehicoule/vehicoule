package org.vehicoule.engine.library

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Listing
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.Tags

internal const val DAY_MS = 86_400_000L

internal class FakeFolders : Folders {
    private data class Stored(
        val file: FoundFile,
        val tags: Tags,
        val cover: Cover?,
        val unreadable: Boolean,
    )

    private val entries = LinkedHashMap<String, LinkedHashMap<String, Stored>>()
    private val byLocation = HashMap<String, Stored>()

    val lost = mutableSetOf<String>()
    val failed = mutableMapOf<String, Throwable>()
    val incomplete = mutableSetOf<String>()

    val listCalls = AtomicInteger()
    val tagCalls = AtomicInteger()
    val coverCalls = AtomicInteger()
    val activeLists = AtomicInteger()
    val maxActiveLists = AtomicInteger()
    val activeTags = AtomicInteger()
    val maxActiveTags = AtomicInteger()

    var onList: (suspend (folder: String) -> Unit)? = null
    var onTags: (suspend (file: FoundFile, call: Int) -> Unit)? = null
    var onCover: (suspend (file: FoundFile) -> Unit)? = null

    override fun contains(outer: String, inner: String): Boolean =
        inner == outer || inner.startsWith("$outer/")

    fun put(
        folder: String,
        path: String,
        tags: Tags = Tags(),
        bytes: Long = 1_000L,
        modifiedAtMs: Long = 1_000L,
        cover: Cover? = null,
        unreadable: Boolean = false,
    ): FoundFile =
        synchronized(this) {
            val location = "$folder/$path"
            val name = path.substringAfterLast('/')
            val parent = path.substringBeforeLast('/', "")
            val file = FoundFile(location, name, parent, bytes, modifiedAtMs)
            val stored = Stored(file, tags, cover, unreadable)
            entries.getOrPut(folder) { LinkedHashMap() }[location] = stored
            byLocation[location] = stored
            file
        }

    fun remove(folder: String, path: String) {
        synchronized(this) {
            val location = "$folder/$path"
            entries[folder]?.remove(location)
            byLocation.remove(location)
        }
    }

    fun move(
        fromFolder: String,
        fromPath: String,
        toFolder: String = fromFolder,
        toPath: String,
        tags: Tags? = null,
        cover: Cover? = null,
        keepCover: Boolean = true,
    ): FoundFile =
        synchronized(this) {
            val fromLocation = "$fromFolder/$fromPath"
            val old =
                checkNotNull(entries[fromFolder]?.remove(fromLocation)) { "missing $fromLocation" }
            byLocation.remove(fromLocation)
            put(
                folder = toFolder,
                path = toPath,
                tags = tags ?: old.tags,
                bytes = old.file.bytes,
                modifiedAtMs = old.file.modifiedAtMs,
                cover = if (keepCover) old.cover else cover,
                unreadable = old.unreadable,
            )
        }

    fun clearFolder(folder: String) =
        synchronized(this) {
            val removed = entries.remove(folder).orEmpty()
            for (location in removed.keys) byLocation.remove(location)
        }

    override suspend fun list(folder: String): Listing {
        listCalls.incrementAndGet()
        val active = activeLists.incrementAndGet()
        recordMax(maxActiveLists, active)
        try {
            onList?.invoke(folder)
            return synchronized(this) {
                if (folder in lost) throw FolderLost()
                failed[folder]?.let { throw it }
                val files = entries[folder]?.values?.map { it.file }.orEmpty()
                Listing(files, complete = folder !in incomplete)
            }
        } finally {
            activeLists.decrementAndGet()
        }
    }

    override suspend fun tags(file: FoundFile): Tags {
        val call = tagCalls.incrementAndGet()
        val active = activeTags.incrementAndGet()
        recordMax(maxActiveTags, active)
        try {
            onTags?.invoke(file, call)
            val stored = synchronized(this) { checkNotNull(byLocation[file.location]) }
            if (stored.unreadable) throw RuntimeException("cannot read ${file.location}")
            return stored.tags
        } finally {
            activeTags.decrementAndGet()
        }
    }

    override suspend fun cover(file: FoundFile): Cover? {
        coverCalls.incrementAndGet()
        onCover?.invoke(file)
        return synchronized(this) { byLocation[file.location]?.cover }
    }

    private fun recordMax(target: AtomicInteger, value: Int) {
        while (true) {
            val prev = target.get()
            if (value <= prev || target.compareAndSet(prev, value)) return
        }
    }
}

internal class LibraryFixture {
    val dir: File = Files.createTempDirectory("vehicoule-library").toFile()
    val dbPath: String = File(dir, "library.db").path
    val database = Database(dbPath)
    val device = FakeFolders()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var clock: Long = 100L * DAY_MS

    val library: LocalLibrary by lazy { newLibrary() }

    fun newLibrary(customScope: CoroutineScope = scope): LocalLibrary =
        LocalLibrary(database, device, customScope) { clock }

    fun close() {
        scope.cancel()
        runBlocking { database.close() }
        dir.deleteRecursively()
    }

    /** Executes SQL on a short-lived connection after ensuring the schema exists. */
    suspend fun exec(sql: String, vararg args: Any?) {
        database.use {}
        SqliteDriver(dbPath) {}
            .use { driver ->
                driver.execute(null, "PRAGMA foreign_keys = ON", 0)
                driver.execute(null, "PRAGMA busy_timeout = 5000", 0)
                driver.execute(null, sql, args.size) { bindAll(args) }
            }
    }

    suspend fun <T> query(sql: String, vararg args: Any?, read: (SqlCursor) -> T): List<T> {
        database.use {}
        return SqliteDriver(dbPath) {}
            .use { driver ->
                driver.execute(null, "PRAGMA busy_timeout = 5000", 0)
                driver
                    .executeQuery(
                        null,
                        sql,
                        { cursor ->
                            val out = ArrayList<T>()
                            while (cursor.next().value) out += read(cursor)
                            QueryResult.Value(out)
                        },
                        args.size,
                    ) {
                        bindAll(args)
                    }
                    .value
            }
    }

    suspend fun setProgress(
        id: ItemId,
        positionMs: Long?,
        fraction: Double,
        updatedAtMs: Long,
        place: String? = null,
    ) {
        exec(
            "INSERT OR REPLACE INTO progress(item_id, position_ms, place, fraction, updated_at_ms) " +
                "VALUES (?, ?, ?, ?, ?)",
            id.value,
            positionMs,
            place,
            fraction,
            updatedAtMs,
        )
    }

    suspend fun setDownload(id: ItemId, status: String, updatedAtMs: Long) {
        exec(
            "INSERT OR REPLACE INTO download(item_id, status, problem, updated_at_ms) " +
                "VALUES (?, ?, NULL, ?)",
            id.value,
            status,
            updatedAtMs,
        )
    }

    suspend fun setPlugin(id: String, enabled: Boolean, position: Int = 0) {
        exec(
            "INSERT OR REPLACE INTO plugin(id, version, catalogue, hosts, enabled, position) " +
                "VALUES (?, 1, NULL, '[]', ?, ?)",
            id,
            if (enabled) 1L else 0L,
            position.toLong(),
        )
    }

    suspend fun setQueueEntry(entryId: String, itemId: ItemId, position: Int = 0) {
        exec(
            "INSERT OR REPLACE INTO queue_entry(id, item_id, position, original_position) " +
                "VALUES (?, ?, ?, ?)",
            entryId,
            itemId.value,
            position.toLong(),
            position.toLong(),
        )
    }

    suspend fun setFolderAndFile(
        folder: String,
        fileLocation: String,
        itemId: ItemId,
        problem: String? = null,
        missing: Boolean = false,
    ) {
        exec(
            "INSERT INTO folder(location, name, problem) VALUES (?, ?, ?) " +
                "ON CONFLICT(location) DO UPDATE SET problem = excluded.problem",
            folder,
            folder.substringAfterLast('/'),
            problem,
        )
        exec(
            "INSERT OR REPLACE INTO file(location, folder, item_id, bytes, modified_at_ms, missing) " +
                "VALUES (?, ?, ?, 1000, 1000, ?)",
            fileLocation,
            folder,
            itemId.value,
            if (missing) 1L else 0L,
        )
    }

    private fun SqlPreparedStatement.bindAll(args: Array<out Any?>) {
        args.forEachIndexed { index, arg ->
            when (arg) {
                null -> bindString(index, null)
                is String -> bindString(index, arg)
                is Long -> bindLong(index, arg)
                is Int -> bindLong(index, arg.toLong())
                is Double -> bindDouble(index, arg)
                is Float -> bindDouble(index, arg.toDouble())
                is Boolean -> bindBoolean(index, arg)
                is ByteArray -> bindBytes(index, arg)
                else -> error("unsupported SQL argument $arg")
            }
        }
    }
}

internal suspend fun <T> Flow<T>.await(timeoutMs: Long = 5_000, match: (T) -> Boolean): T =
    withTimeout(timeoutMs) { first(match) }

internal class CountingDriver(
    val inner: SqlDriver,
    private val queries: MutableList<String>,
    private val onQuery: (String) -> Unit,
) : SqlDriver by inner {
    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        queries += sql
        onQuery(sql)
        return inner.executeQuery(identifier, sql, mapper, parameters, binders)
    }
}

internal suspend fun <T> Database.countQueries(
    onQuery: (String) -> Unit = {},
    block: suspend () -> T,
): Pair<T, List<String>> {
    val queries = CopyOnWriteArrayList<String>()
    fun swap(name: String, change: (SqlDriver) -> SqlDriver) {
        val field = Database::class.java.getDeclaredField(name).apply { isAccessible = true }
        field.set(this, change(checkNotNull(field.get(this) as SqlDriver?)))
    }
    fun count(driver: SqlDriver) = CountingDriver(driver, queries, onQuery)
    fun stop(driver: SqlDriver) = (driver as CountingDriver).inner
    // Each connection is only touched from its own turn, once it is open.
    use {}
    read {}
    use { swap("driver", ::count) }
    read { swap("reader", ::count) }
    return try {
        block() to queries.toList()
    } finally {
        use { swap("driver", ::stop) }
        read { swap("reader", ::stop) }
    }
}

internal fun track(
    id: String,
    title: String = "Track $id",
    creators: List<Creator> = emptyList(),
    parent: Parent? = null,
    number: Int? = null,
    group: Int? = null,
    durationMs: Long? = 180_000,
    year: Int? = null,
    cover: Cover? = null,
    codes: Codes = Codes(),
    source: Source? = null,
) =
    Item(
        id = ItemId(id),
        universe = Universe.MUSIC,
        kind = Kind.TRACK,
        title = title,
        creators = creators,
        durationMs = durationMs,
        year = year,
        cover = cover,
        codes = codes,
        parent = parent,
        number = number,
        group = group,
        source = source,
    )

internal fun album(
    id: String,
    title: String = "Album $id",
    creators: List<Creator> = emptyList(),
    year: Int? = null,
    cover: Cover? = null,
    count: Int? = null,
    source: Source? = null,
) =
    Item(
        id = ItemId(id),
        universe = Universe.MUSIC,
        kind = Kind.ALBUM,
        title = title,
        creators = creators,
        year = year,
        cover = cover,
        count = count,
        source = source,
    )

internal fun person(
    id: String,
    name: String = "Person $id",
    universe: Universe = Universe.MUSIC,
    source: Source? = null,
) = Item(id = ItemId(id), universe = universe, kind = Kind.PERSON, title = name, source = source)

internal fun film(id: String, title: String = "Film $id", cover: Cover? = null) =
    Item(id = ItemId(id), universe = Universe.VIDEO, kind = Kind.FILM, title = title, cover = cover)

internal fun series(id: String, title: String = "Series $id") =
    Item(id = ItemId(id), universe = Universe.VIDEO, kind = Kind.SERIES, title = title)

internal fun episode(
    id: String,
    title: String = "Episode $id",
    parent: Parent? = null,
    creators: List<Creator> = emptyList(),
) =
    Item(
        id = ItemId(id),
        universe = Universe.VIDEO,
        kind = Kind.EPISODE,
        title = title,
        parent = parent,
        creators = creators,
    )

internal fun book(id: String, title: String = "Book $id", creators: List<Creator> = emptyList()) =
    Item(
        id = ItemId(id),
        universe = Universe.BOOKS,
        kind = Kind.BOOK,
        title = title,
        creators = creators,
    )

internal fun chapter(
    id: String,
    title: String = "Chapter $id",
    parent: Parent? = null,
    creators: List<Creator> = emptyList(),
) =
    Item(
        id = ItemId(id),
        universe = Universe.BOOKS,
        kind = Kind.CHAPTER,
        title = title,
        parent = parent,
        creators = creators,
    )
