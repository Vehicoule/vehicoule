package org.vehicoule.engine

import app.cash.sqldelight.db.QueryResult
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
    fun `a change signal never opens the database or waits for the writer`() = runBlocking {
        assertEquals(0L, database.changes("item").first())
        assertFalse(File(folder, "library.db").exists())

        val first = CompletableDeferred<Unit>()
        val seen = async {
            database.changes("item").onEach { first.complete(Unit) }.take(2).toList()
        }
        withTimeout(5_000) {
            first.await()
            duringAWrite { assertEquals(0L, database.changes("item").first()) }
            database.use { settingQueries.setSetting("theme", "dark") }
            database.use { add("1") }
            val ticks = seen.await()
            assertEquals(2, ticks.size)
            assertTrue(ticks[1] > ticks[0])
        }
    }

    /** [block] runs once the write is under way, or [atOnce] behind it, before anything is open. */
    private suspend fun duringAWrite(atOnce: Boolean = false, block: suspend () -> Unit) =
        coroutineScope {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val writing =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    database.use {
                        add("2")
                        started.complete(Unit)
                        runBlocking { finish.await() }
                    }
                }
            if (!atOnce) started.await()
            // A wait for the writer cannot be cancelled: let it end, or this test never would.
            val giveUp = launch {
                delay(5_000)
                finish.complete(Unit)
            }
            try {
                block()
                assertTrue(writing.isActive, "it waited for the write")
            } finally {
                giveUp.cancel()
                finish.complete(Unit)
            }
        }

    @Test
    fun `the first read of a known library does not wait for the first write`() = runBlocking {
        database.use { add("1") }
        database.close()
        duringAWrite(atOnce = true) {
            assertEquals(listOf("Song 1"), database.read { titles() })
        }
    }

    @Test
    fun `nothing stays open when a read meets the end`() = runBlocking {
        database.use { add("1") }
        database.read { titles() }
        lateinit var closing: Job
        lateinit var reading: Job
        duringAWrite {
            closing = launch(Dispatchers.IO) { database.close() }
            delay(200)
            reading = launch(Dispatchers.IO) { database.read { titles() } }
            delay(200)
            assertFalse(reading.isCompleted, "it read while the library was closing")
        }
        closing.join()
        reading.join()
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
        assertEquals(11L, Tables.Schema.version)
        for (version in 1..10) migrate(version)
    }

    /** The sessions and queues once [rows] were kept by version 6. */
    private suspend fun queuesAfter(name: String, vararg rows: String): List<String> {
        val path = File(folder, "$name.db").path
        SqliteDriver(path) {}
            .use { driver ->
                createFirst(driver)
                Tables.Schema.migrate(driver, 1, 6)
                for (row in rows) driver.execute(null, "INSERT INTO $row", 0)
            }
        setVersion(path, 6)
        val older = Database(path)
        return older
            .use {
                sessionQueries
                    .sessions()
                    .executeAsList()
                    .sortedBy { it.universe }
                    .map { row ->
                        val session = sessionQueries.readSession(row.universe).executeAsOne()
                        val queue = sessionQueries.readQueue(row.universe).executeAsList()
                        "${row.universe} ${row.present} ${row.repeat} ${session.entry_id} " +
                            "${session.position_ms} ${session.heard_ms} ${queue.map { it.id }}"
                    }
            }
            .also { older.close() }
    }

    @Test
    fun `the queue kept before goes to the universe of its items`() = runBlocking {
        val song =
            "item(id, universe, kind, title, sort_title) VALUES ('s','music','track','S','s')"
        val film = "item(id, universe, kind, title, sort_title) VALUES ('f','video','film','F','f')"
        fun session(entry: String) = "session VALUES (1,$entry,65000,0,0,'all',90000,5,7,NULL,1)"
        assertEquals(
            listOf("music 1 all null 65000 7 []"),
            queuesAfter("empty", session("NULL")),
        )
        assertEquals(
            listOf("video 1 all a 65000 7 [a, b]"),
            queuesAfter(
                "video",
                film,
                "queue_entry VALUES ('b','f',1,1),('a','f',0,0)",
                session("'a'"),
            ),
        )
        assertEquals(
            listOf("music 0 all null 0 null [a, c]", "video 1 all b 65000 7 [b]"),
            queuesAfter(
                "both",
                song,
                film,
                "queue_entry VALUES ('a','s',0,0),('b','f',1,1),('c','s',2,2)",
                session("'b'"),
            ),
        )
        assertEquals(emptyList(), queuesAfter("nothing"))
    }

    private fun createFirst(driver: SqliteDriver) {
        val schema = checkNotNull(javaClass.getResource("/schema-1.sql")).readText()
        for (statement in statements(schema)) driver.execute(null, statement, 0)
    }

    private suspend fun migrate(version: Int) {
        val path = File(folder, "older-$version.db").path
        SqliteDriver(path) {}
            .use { driver ->
                createFirst(driver)
                driver.execute(
                    null,
                    "INSERT INTO item(id, universe, kind, title, sort_title) " +
                        "VALUES ('1', 'music', 'track', 'Song 1', 'song 1')",
                    0,
                )
                driver.execute(
                    null,
                    "INSERT INTO play(item_id, started_at_ms, played_ms) VALUES ('1', 1000, 60000)",
                    0,
                )
                driver.execute(null, "INSERT INTO source VALUES ('north', 't1', '1', 'origin')", 0)
                driver.execute(
                    null,
                    "INSERT INTO download(item_id, status, updated_at_ms) VALUES ('1', 'done', 1)",
                    0,
                )
                driver.execute(
                    null,
                    "INSERT INTO download_reason(item_id, owner_id) VALUES ('1', '1')",
                    0,
                )
                driver.execute(null, "INSERT INTO session VALUES (1,'e',65000,0,0,'off')", 0)
                if (version >= 2) {
                    Tables.Schema.migrate(driver, 1, 2)
                    driver.execute(null, "INSERT INTO user_list VALUES ('l','music','Bay',1,1)", 0)
                    driver.execute(null, "INSERT INTO user_list_entry VALUES ('e','l','1',0,1)", 0)
                    driver.execute(
                        null,
                        "INSERT INTO setting VALUES ('download_skip:e',''),('download_skip:gone',''),('theme','dark')",
                        0,
                    )
                }
                if (version >= 3) Tables.Schema.migrate(driver, 2, version.toLong())
            }
        setVersion(path, version)
        val older = Database(path)
        older.use {
            assertEquals(listOf("Song 1"), titles())
            val session = sessionQueries.readSession("music").executeAsOne()
            assertEquals(65_000L, session.position_ms)
            assertEquals(null, session.duration_ms)
            assertEquals(null, session.started_at_ms)
            assertEquals("1", sourceQueries.itemOf("north", "t1").executeAsOne())
            // Without its reason, a download is thrown away.
            assertEquals("1", downloadsQueries.reasons().executeAsOne().owner_id)
            assertEquals(1, libraryQueries.historyOf("music").executeAsList().size)
        }
        if (version >= 2) {
            fun skips() =
                SqliteDriver(path) {}
                    .use { driver ->
                        driver
                            .executeQuery(
                                null,
                                "SELECT count(*) FROM download_skip",
                                { cursor ->
                                    check(cursor.next().value)
                                    QueryResult.Value(cursor.getLong(0))
                                },
                                0,
                            )
                            .value
                    }
            assertEquals(1L, skips())
            older.use {
                assertEquals(null, settingQueries.setting("download_skip:e").executeAsOneOrNull())
                assertEquals(
                    null,
                    settingQueries.setting("download_skip:gone").executeAsOneOrNull(),
                )
                assertEquals("dark", settingQueries.setting("theme").executeAsOne())
                listsQueries.deleteList("l")
            }
            assertEquals(0L, skips())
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
    fun `the first search and the first write may open the library together`() = runBlocking {
        database.use { add("1") }
        // Opening is a race: enough times to lose it.
        repeat(60) {
            database.close()
            listOf(
                    async(Dispatchers.IO) { database.read { titles() } },
                    async(Dispatchers.IO) { database.use { titles() } },
                )
                .awaitAll()
                .forEach { assertEquals(listOf("Song 1"), it) }
        }
    }

    @Test
    fun `opening a library that is up to date writes nothing`() = runBlocking {
        database.use { add("1") }
        database.close()
        assertEquals(listOf("Song 1"), titles())
        assertEquals(0, File(folder, "library.db-wal").length())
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
