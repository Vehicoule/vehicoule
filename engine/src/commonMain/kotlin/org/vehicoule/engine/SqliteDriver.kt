package org.vehicoule.engine

import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement

/**
 * Runs SQLDelight on the SQLite we ship, so every system has the same version, with full text
 * search.
 *
 * Never name `SQLiteException` in this module: Android throws `android.database.SQLException`
 * instead and the class is missing there. Both are a [RuntimeException] with SQLite's message.
 *
 * One connection and no lock: only [Database] may use it, one call at a time.
 */
// ponytail: statements are prepared on every call; cache them by identifier if imports get slow.
internal class SqliteDriver(
    path: String,
    private val begin: String = "BEGIN IMMEDIATE",
    private val changed: (tables: Array<out String>) -> Unit,
) : SqlDriver {
    private val connection = BundledSQLiteDriver().open(path)
    private var transaction: Transaction? = null

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> =
        connection.prepare(sql).use { statement ->
            binders?.invoke(Bindings(statement))
            // Read before the statement closes.
            QueryResult.Value(mapper(Cursor(statement)).value)
        }

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        connection.prepare(sql).use { statement ->
            binders?.invoke(Bindings(statement))
            statement.step()
        }
        return connection.prepare("SELECT changes()").use {
            it.step()
            QueryResult.Value(it.getLong(0))
        }
    }

    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        val enclosing = transaction
        if (enclosing == null) connection.execSQL(begin)
        return QueryResult.Value(Transaction(enclosing).also { transaction = it })
    }

    override fun currentTransaction(): Transacter.Transaction? = transaction

    /**
     * SQLDelight calls this once a write is really done. [Database.watch] replaces its own
     * listeners.
     */
    override fun notifyListeners(vararg queryKeys: String) = changed(queryKeys)

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun close() = connection.close()

    private inner class Transaction(override val enclosingTransaction: Transaction?) :
        Transacter.Transaction() {
        override fun endTransaction(successful: Boolean): QueryResult<Unit> {
            transaction = enclosingTransaction
            if (enclosingTransaction == null) {
                // SQLite may already have rolled back by itself, on a full disk for instance.
                if (successful) connection.execSQL("COMMIT")
                else if (connection.inTransaction()) connection.execSQL("ROLLBACK")
            }
            return QueryResult.Unit
        }
    }

    /** SQLDelight counts from 0, SQLite from 1. */
    private class Bindings(private val statement: SQLiteStatement) : SqlPreparedStatement {
        private fun <T> bind(index: Int, value: T?, set: (Int, T) -> Unit) =
            if (value == null) statement.bindNull(index + 1) else set(index + 1, value)

        override fun bindBytes(index: Int, bytes: ByteArray?) =
            bind(index, bytes, statement::bindBlob)

        override fun bindLong(index: Int, long: Long?) = bind(index, long, statement::bindLong)

        override fun bindDouble(index: Int, double: Double?) =
            bind(index, double, statement::bindDouble)

        override fun bindString(index: Int, string: String?) =
            bind(index, string, statement::bindText)

        override fun bindBoolean(index: Int, boolean: Boolean?) =
            bindLong(index, boolean?.let { if (it) 1 else 0 })
    }

    private class Cursor(private val statement: SQLiteStatement) : SqlCursor {
        private fun <T> read(index: Int, get: (Int) -> T): T? =
            if (statement.isNull(index)) null else get(index)

        override fun next() = QueryResult.Value(statement.step())

        override fun getString(index: Int) = read(index, statement::getText)

        override fun getLong(index: Int) = read(index, statement::getLong)

        override fun getBytes(index: Int) = read(index, statement::getBlob)

        override fun getDouble(index: Int) = read(index, statement::getDouble)

        override fun getBoolean(index: Int) = getLong(index)?.let { it != 0L }
    }
}
