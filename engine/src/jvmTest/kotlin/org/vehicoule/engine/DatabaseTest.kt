package org.vehicoule.engine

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
        setVersion(path, 1)
        assertEquals(listOf("Song 1"), Database(path).use { titles() })
    }

    @Test
    fun `deleting an item leaves nothing in the search`() = runBlocking {
        database.use {
            add("1")
            itemQueries.indexItem("", "1")
            itemQueries.deleteItem("1")
        }
        assertEquals(
            emptyList(),
            database.watch("item") { itemQueries.searchTitles("song", 5).executeAsList() }.first(),
        )
    }

    private fun Tables.add(id: String) =
        itemQueries.insertItem(id, "music", "track", "Song $id", "song $id")

    private fun Tables.titles() = itemQueries.titles().executeAsList()

    private suspend fun titles() = database.use { titles() }

    private fun setVersion(path: String, version: Int) =
        SqliteDriver(path) {}.use { it.execute(null, "PRAGMA user_version = $version", 0) }
}
