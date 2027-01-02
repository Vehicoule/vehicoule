package org.vehicoule.engine.downloads

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Storage
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.makeList
import org.vehicoule.engine.plugins.FakeReply

class DownloadCommandsTest {
    @Test
    fun `running beats waiting then paused then failed`() = downloadsTest {
        val songs = listOf(item("lost"), item("busy"), item("next"), item("last"))
        val gate = Gate()
        server.resolve = { if (it == "lost") 404 else 200 }
        server.respond = { Response(original(it.key), beforeRead = { gate.stop() }) }
        val list = library.makeList(Universe.MUSIC, "Weather", songs)
        downloads.startList(list)
        status(songs.first().id, DownloadStatus.FAILED)
        assertEquals(DownloadStatus.RUNNING, states[list]?.status)
        downloads.pause(setOf(songs.last().id))
        status(songs.last().id, DownloadStatus.PAUSED)
        assertEquals(DownloadStatus.RUNNING, states[list]?.status)
        downloads.pause(setOf(list))
        status(songs[1].id, DownloadStatus.PAUSED)
        assertEquals(DownloadStatus.PAUSED, states[list]?.status)
        downloads.resume(setOf(songs.last().id))
        network.connection.value = Connection.NONE
        status(songs.last().id, DownloadStatus.WAITING)
        assertEquals(DownloadStatus.WAITING, states[list]?.status)
        gate.release()
    }

    @Test
    fun `a full database rolls back list and removal requests and can be used again`() =
        downloadsTest {
            val song = item()
            val list = library.makeList(Universe.MUSIC, "Sea", listOf(song))
            refuse("INSERT ON download_group")
            downloads.startList(list)
            drainCommands()
            assertEquals(Problem.NO_SPACE, states[list]?.problem)
            assertEquals(DownloadStatus.PAUSED, states[list]?.status)
            assertTrue(song.id !in states)
            allow()
            downloads.resume(setOf(list))
            done(list)
            refuse("DELETE ON download_reason")
            downloads.remove(setOf(list))
            assertEquals(DownloadStatus.DONE, states[list]?.status)
            onlyFile(original(song.title))
            allow()
            downloads.remove(setOf(list))
            gone(setOf(list, song.id))
            storage(0)
        }

    @Test
    fun `an album that did not fit then paused by the user waits for the user`() = downloadsTest {
        val album = item("tide", Kind.ALBUM)
        val gate = Gate()
        var attempts = 0
        server.http.route("$SITE/page/tide/0") {
            if (++attempts > 1) gate.stop()
            FakeReply.text("""["reed"]""")
        }
        refuse("INSERT ON download_group")
        downloads.start(album)
        status(album.id, DownloadStatus.PAUSED)
        assertEquals(Problem.NO_SPACE, states[album.id]?.problem)
        allow()
        limit(1_000_000)
        drainCommands()
        downloads.resume(setOf(album.id))
        gate.reached.await()
        downloads.pause(setOf(album.id))
        status(album.id, DownloadStatus.PAUSED)
        gate.release()
        limit(null)
        drainCommands()
        assertEquals(2, attempts)
        assertEquals(DownloadStatus.PAUSED, states[album.id]?.status)
    }

    @Test
    fun `a song that did not fit is asked for again as a song`() = downloadsTest {
        val song = item()
        refuse("INSERT ON download")
        downloads.start(song)
        status(song.id, DownloadStatus.PAUSED)
        allow()
        downloads.resume(setOf(song.id))
        done(song.id)
        onlyFile(original(song.title))
    }

    @Test
    fun `a refused status write cannot start a phantom transfer or kill the command loop`() =
        downloadsTest {
            val song = item()
            val ids = setOf(song.id)
            network.connection.value = Connection.NONE
            downloads.start(song)
            refuse("UPDATE ON download")
            downloads.pause(ids)
            status(song.id, DownloadStatus.PAUSED)
            network.connection.value = Connection.FREE
            downloads.resume(ids)
            drainCommands()
            assertEquals(DownloadStatus.PAUSED, states[song.id]?.status)
            assertEquals(Problem.NO_SPACE, states[song.id]?.problem)
            assertTrue(server.opens.isEmpty())
            allow()
            downloads.resume(ids)
            done(song.id)
            onlyFile(original(song.title))
        }

    private fun DownloadFixture.refuse(operation: String) {
        reader().use {
            it.execute(
                null,
                "CREATE TRIGGER full BEFORE $operation BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END",
                0,
            )
        }
    }

    private fun DownloadFixture.allow() {
        reader().use { it.execute(null, "DROP TRIGGER full", 0) }
    }

    @Test
    fun `a large group reuses unchanged rows and never lists the folder for each song`() =
        downloadsTest {
            val songs = (1..5000).map { item("wave-$it") }
            val list = library.makeList(Universe.MUSIC, "Waves", songs)
            val gate = Gate()
            server.respond = { call ->
                Response(
                    original(call.key),
                    beforeRead = { if (call.key != songs.first().title) gate.stop() },
                )
            }
            files.steps.clear()
            downloads.startList(list)
            drainCommands()
            val last = states.getValue(songs.last().id)
            done(songs.first().id)
            assertSame(last, states[songs.last().id])
            assertEquals(5001, states.size)
            assertTrue(Step.LISTED !in files.steps)
            downloads.pause(setOf(list))
            status(list, DownloadStatus.PAUSED)
            gate.release()
        }

    @Test
    fun `the first storage measurement never precedes recovered job rows`() = downloadsTest {
        val song = item()
        network.connection.value = Connection.NONE
        downloads.start(song)
        drainCommands()
        kill()
        var first: Storage? = null
        boot { rows -> if (song.id in rows && first == null) first = downloads.storage.value }
        status(song.id, DownloadStatus.WAITING)
        assertEquals(Storage(), first)
        storage(0)
    }

    @Test
    fun `a song asked again while it is being removed comes back`() = downloadsTest {
        val song = item()
        downloads.start(song)
        done(song.id)
        val gate = files.stopAt(Step.DELETE)
        val removal = test.launch { downloads.remove(setOf(song.id)) }
        gate.reached.await()
        downloads.start(song)
        gate.release()
        removal.join()
        done(song.id)
        onlyFile(original(song.title))
    }

    @Test
    fun `a merge into an active download keeps both lists and the original transfer`() =
        downloadsTest {
            val song = item()
            val other = item("same")
            val first = library.makeList(Universe.MUSIC, "One", listOf(song))
            val second = library.makeList(Universe.MUSIC, "Two", listOf(other))
            val gate = files.stopAt(Step.WRITTEN)
            downloads.start(song)
            gate.reached.await()
            downloads.startList(first)
            assertFalse(join(song.id, other.id))
            assertTrue(join(other.id, song.id))
            downloads.startList(second)
            downloads.remove(setOf(first))
            gate.release()
            done(second)
            downloads.remove(setOf(second))
            done(song.id)
            assertEquals(1, server.calls.size)
            onlyFile(original(song.title))
            downloads.remove(setOf(song.id))
            storage(0)
        }

    @Test
    fun `editing an un-downloaded list does no download work`() = downloadsTest {
        drainCommands()
        files.freeReads = 0
        val song = item()
        val list = library.makeList(Universe.MUSIC, "Idle", listOf(song))
        library.renameList(list, "Still idle")
        library.addToList(list, listOf(item("other")))
        drainCommands()
        assertEquals(0, files.freeReads)
    }

    @Test
    fun `a database error in pause or resume does not stop the download loop`() = downloadsTest {
        val song = item()
        val ids = setOf(song.id)
        network.connection.value = Connection.NONE
        downloads.start(song)
        status(song.id, DownloadStatus.WAITING)
        reader().use {
            it.execute(
                null,
                "CREATE TRIGGER broken BEFORE UPDATE ON download BEGIN SELECT RAISE(ABORT, 'database disk image is malformed'); END",
                0,
            )
        }
        downloads.pause(ids)
        downloads.resume(ids)
        drainCommands()
        reader().use { it.execute(null, "DROP TRIGGER broken", 0) }
        network.connection.value = Connection.FREE
        downloads.resume(ids)
        done(song.id)
        onlyFile(original(song.title))
    }

    @Test
    fun `download queries drive from download tables instead of scanning items or list entries`() =
        downloadsTest {
            val plans = mutableMapOf<String, List<String>>()
            reader().use { real ->
                fun explain(sql: String): List<String> =
                    real
                        .executeQuery(
                            null,
                            "EXPLAIN QUERY PLAN $sql",
                            { cursor ->
                                val out = mutableListOf<String>()
                                while (cursor.next().value) out += cursor.getString(3).orEmpty()
                                QueryResult.Value(out)
                            },
                            0,
                        )
                        .value
                val probe =
                    object : SqlDriver by real {
                        override fun <R> executeQuery(
                            identifier: Int?,
                            sql: String,
                            mapper: (SqlCursor) -> QueryResult<R>,
                            parameters: Int,
                            binders: (SqlPreparedStatement.() -> Unit)?,
                        ): QueryResult<R> {
                            plans[sql] = explain(sql)
                            return real.executeQuery(identifier, sql, mapper, parameters, binders)
                        }

                        override fun execute(
                            identifier: Int?,
                            sql: String,
                            parameters: Int,
                            binders: (SqlPreparedStatement.() -> Unit)?,
                        ): QueryResult<Long> {
                            plans[sql] = explain(sql)
                            return real.execute(identifier, sql, parameters, binders)
                        }
                    }
                val queries = Tables(probe).downloadsQueries
                queries.covers().executeAsList()
                queries.addListReasons()
                queries.addMissing(0L)
            }
            assertEquals(3, plans.size)
            for ((sql, steps) in plans) {
                val text = steps.joinToString("\n")
                assertFalse("SCAN i" in text, "$sql\n$text")
                assertFalse("SCAN e" in text, "$sql\n$text")
                assertFalse("SCAN f" in text, "$sql\n$text")
            }
        }
}
