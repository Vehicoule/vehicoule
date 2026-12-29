package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.rewrite

class RefreshTest {
    private val env = LibraryFixture()
    private val library = env.library

    @AfterTest fun clean() = env.close()

    @Test
    fun `a like checks membership without rebuilding saved and a retag still shows`() =
        runBlocking {
            val song = track("one")
            library.save(listOf(song), true)
            val ready = CompletableDeferred<Unit>()
            val updated = CompletableDeferred<Unit>()
            val observer = launch {
                library.shelf(Shelf.SAVED, Universe.MUSIC).collect {
                    ready.complete(Unit)
                    if (it.single().title == "Edited") updated.complete(Unit)
                }
            }
            ready.await()
            val checked = CompletableDeferred<Unit>()
            val (_, queries) =
                env.database.countQueries(
                    onQuery = { sql ->
                        if ("saved_at_ms IS NOT NULL" in sql && "FROM item" in sql)
                            checked.complete(Unit)
                    },
                ) {
                    library.like(song, true)
                    withTimeout(5000) { checked.await() }
                    env.database.use {}
                }
            env.database.use { rewrite(song.id, song.copy(title = "Edited")) }
            withTimeout(5000) { updated.await() }
            observer.cancelAndJoin()
            assertEquals(0, queries.count { "FROM creator" in it || "FROM code" in it })
        }

    @Test
    fun `updating progress does not read availability or marks`() = runBlocking {
        val item = film("f")
        library.save(listOf(item), true)
        library.marks.await { item.id in it.saved && item.id in it.unavailable }
        val (_, queries) =
            env.database.countQueries {
                env.database.use { sessionQueries.saveProgress("f", 5000, 0.25, env.clock) }
                library.marks.await { it.progress[item.id] == 0.25f }
            }
        assertEquals(0, queries.count { "FROM file" in it || "FROM mark" in it })
    }

    @Test
    fun `a newly saved item is never reported available before its availability is read`() =
        runBlocking {
            repeat(30) {
                val item = film("f$it")
                library.save(listOf(item), true)
                val snapshot = library.marks.first { item.id in it.saved }
                assertTrue(item.id in snapshot.unavailable)
            }
        }

    @Test
    fun `finish publishes the tick and reset together`() = runBlocking {
        repeat(30) {
            val item = film("f$it")
            library.save(listOf(item), true)
            library.marks.await { item.id in it.saved }
            env.database.use { sessionQueries.saveProgress(item.id.value, 5000, 0.25, env.clock) }
            library.marks.await { item.id in it.progress }
            val change =
                async(start = CoroutineStart.UNDISPATCHED) {
                    library.marks.first { item.id in it.finished || item.id !in it.progress }
                }
            library.finish(listOf(item), true)
            val snapshot = change.await()
            assertTrue(item.id in snapshot.finished && item.id !in snapshot.progress)
        }
    }

    @Test
    fun `multiword search limits each ranking tier in SQLite`() = runBlocking {
        val item = track("one", "Cold Sea")
        library.save(listOf(item), true)
        val (found, queries) =
            env.database.countQueries { library.search("c s", Universe.MUSIC, 1) }
        assertEquals(listOf(item.id), found.map { it.id })
        val fts = queries.filter { "item_search MATCH" in it }
        assertEquals(1, fts.size)
        assertTrue("LIMIT" in fts.single())
    }
}
