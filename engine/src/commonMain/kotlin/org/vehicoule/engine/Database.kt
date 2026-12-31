package org.vehicoule.engine

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.engine.db.Tables

/**
 * The library file. Every call runs alone and away from the caller's thread, so two transactions
 * can never mix.
 */
class Database(private val path: String) {
    // A restore must see all batches of a scan before deciding that a file is unique.
    internal val scanOrRestore = Mutex()
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private val writes = MutableStateFlow(emptyMap<String, Long>())

    /** Opened by the first call. Only touched from [oneAtATime]. */
    private var driver: SqlDriver? = null

    private val reading = Mutex()

    /** Only touched with [reading]. */
    private var reader: SqlDriver? = null

    /** A transaction, all or nothing. */
    internal suspend fun <T> use(block: Tables.() -> T): T =
        withContext(oneAtATime) {
            val tables = Tables(driver ?: open().also { driver = it })
            tables.transactionWithResult { tables.block() }
        }

    /** Sees what is written so far, and never waits for a write. */
    internal suspend fun <T> read(block: Tables.() -> T): T = reading.withLock {
        withContext(Dispatchers.IO) {
            if (reader == null) reader = openReader()
            if (reader == null) {
                // Only the writer creates or updates the tables.
                use {}
                reader = openReader()
            }
            val tables = Tables(checkNotNull(reader))
            tables.transactionWithResult { tables.block() }
        }
    }

    /** Emits now, then again after each write to one of [tables], without opening a transaction. */
    internal fun changes(vararg tables: String): Flow<Long> =
        writes.map { now -> tables.sumOf { now[it] ?: 0L } }.distinctUntilChanged()

    /**
     * Asks now, then again after each write to one of [tables]. Two quick writes may give one
     * answer.
     */
    internal fun <T> watch(vararg tables: String, query: Tables.() -> T): Flow<T> =
        changes(*tables).map { use(query) }.distinctUntilChanged()

    suspend fun close() = reading.withLock {
        withContext(oneAtATime) {
            reader?.close()
            reader = null
            driver?.close()
            driver = null
        }
    }

    /** Null when the tables are not those of this version. */
    private fun openReader(): SqlDriver? {
        val reader = SqliteDriver(path, begin = "BEGIN") {}
        try {
            reader.number("PRAGMA busy_timeout = 5000")
            reader.number("PRAGMA query_only = ON")
            if (reader.number("PRAGMA user_version") == Tables.Schema.version) return reader
        } catch (e: Throwable) {
            reader.close()
            throw e
        }
        reader.close()
        return null
    }

    private fun open(): SqlDriver {
        val driver =
            SqliteDriver(path) { tables ->
                writes.update { it + tables.map { table -> table to (it[table] ?: 0) + 1 } }
            }
        try {
            prepare(driver)
        } catch (e: Throwable) {
            driver.close()
            throw e
        }
        return driver
    }

    private fun prepare(driver: SqlDriver) {
        // Not all of these answer with a row, but reading none is harmless.
        for (setting in
            listOf(
                // First: the reader may be opening the same file.
                "busy_timeout = 5000",
                "foreign_keys = ON",
                "journal_mode = WAL",
                "synchronous = NORMAL",
            )) driver.number("PRAGMA $setting")
        Tables(driver).transaction {
            val version = checkNotNull(driver.number("PRAGMA user_version"))
            val current = Tables.Schema.version
            check(version <= current) {
                "the library was written by a newer version of the app ($version, this one knows $current)"
            }
            // On a full disk, a library that is up to date must still open.
            if (version == current) return@transaction
            if (version == 0L) Tables.Schema.create(driver)
            else Tables.Schema.migrate(driver, version, current)
            driver.execute(null, "PRAGMA user_version = $current", 0)
        }
    }

    private fun SqlDriver.number(sql: String): Long? =
        executeQuery(
                null,
                sql,
                { QueryResult.Value(if (it.next().value) it.getLong(0) else null) },
                0,
            )
            .value
}
