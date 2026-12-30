package org.vehicoule.engine

import app.cash.sqldelight.db.QueryResult
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.engine.db.Tables

class DatabaseTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()
    private val database = Database(File(folder, "library.db").path)

    @AfterTest
    fun clean() {
        runBlocking { database.close() }
        folder.deleteRecursively()
    }

    @Test fun `works on this computer`() = runBlocking { println(checkDatabase(folder)) }

    @Test
    fun `a failure in the middle writes nothing`() = runBlocking {
        assertFailsWith<IllegalStateException> {
            database.use {
                add("1")
                error("stop")
            }
        }
        assertEquals(emptyList(), titles())
    }

    @Test
    fun `calls from everywhere never mix`() = runBlocking {
        (1..50).map { async { database.use { add("$it") } } }.awaitAll()
        assertEquals(50, titles().size)
    }

    @Test
    fun `a watcher sees the write that follows, and only those of its tables`() = runBlocking {
        val first = CompletableDeferred<Unit>()
        var asked = 0
        val seen = async {
            database
                .watch("item") {
                    asked++
                    titles()
                }
                .onEach { first.complete(Unit) }
                .take(2)
                .toList()
        }
        withTimeout(5_000) {
            first.await()
            database.use { settingQueries.setSetting("theme", "dark") }
            database.use { add("1") }
            assertEquals(listOf(emptyList(), listOf("Song 1")), seen.await())
        }
        assertEquals(2, asked)
    }

    @Test
    fun `a library from a newer version is refused and left alone`() = runBlocking {
        val path = File(folder, "newer.db").path
        Database(path).run {
            use { add("1") }
            close()
        }
        setVersion(path, 99)
        assertFailsWith<IllegalStateException> { Database(path).use { titles() } }
        setVersion(path, Tables.Schema.version.toInt())
        assertEquals(listOf("Song 1"), Database(path).use { titles() })
    }

    @Test
    fun `an older library becomes the same as a new one and keeps its content`() = runBlocking {
        val path = File(folder, "older.db").path
        val schema = checkNotNull(javaClass.getResource("/schema-1.sql")).readText()
        SqliteDriver(path) {}
            .use { driver ->
                for (statement in statements(schema)) driver.execute(null, statement, 0)
                driver.execute(
                    null,
                    "INSERT INTO item(id, universe, kind, title, sort_title) " +
                        "VALUES ('1', 'music', 'track', 'Song 1', 'song 1')",
                    0,
                )
                driver.execute(null, "INSERT INTO source VALUES ('north', 't1', '1', 'origin')", 0)
            }
        setVersion(path, 1)
        val older = Database(path)
        older.use {
            assertEquals(listOf("Song 1"), titles())
            assertEquals("1", sourceQueries.itemOf("north", "t1").executeAsOne())
        }
        older.close()
        titles()
        assertEquals(shape(File(folder, "library.db").path), shape(path))
    }

    /**
     * Triggers have `;` inside: a statement ends with one at the end of a line, outside of them.
     */
    private fun statements(schema: String): List<String> =
        schema
            .lines()
            .joinToString("\n") { it.substringBefore("--") }
            .replace(Regex(";\\s*\n(?=\\s*END;)"), "\u0000")
            .split(Regex(";\\s*\n"))
            .map { it.replace("\u0000", ";\n").trim() }
            .filter { it.isNotEmpty() }

    /** Every table and index, without the spaces and comments that change nothing. */
    private fun shape(path: String): Map<String, String> =
        SqliteDriver(path) {}
            .use { driver ->
                driver
                    .executeQuery(
                        null,
                        "SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL",
                        { cursor ->
                            val found = sortedMapOf<String, String>()
                            while (cursor.next().value) {
                                found[cursor.getString(0)!!] =
                                    cursor
                                        .getString(1)!!
                                        .replace(Regex("--[^\n]*"), "")
                                        .replace(Regex("[\\s\"]+"), "")
                            }
                            QueryResult.Value(found)
                        },
                        0,
                    )
                    .value
            }

    @Test
    fun `deleting an item leaves nothing in the search`() = runBlocking {
        database.use {
            add("1")
            itemQueries.index("", "1")
            itemQueries.delete("1")
        }
        assertEquals(
            emptyList(),
            database.watch("item") { itemQueries.searchTitles("song", 5).executeAsList() }.first(),
        )
    }

    private fun Tables.add(id: String) =
        itemQueries.put(id, "music", "track", "Song $id", "song $id")

    private fun Tables.titles() = itemQueries.titles().executeAsList()

    private suspend fun titles() = database.use { titles() }

    private fun setVersion(path: String, version: Int) =
        SqliteDriver(path) {}.use { it.execute(null, "PRAGMA user_version = $version", 0) }
}
