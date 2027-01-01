package org.vehicoule.engine

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.EntryId
import org.vehicoule.api.FolderState
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Place
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.api.Theme
import org.vehicoule.api.Universe
import org.vehicoule.engine.library.LibraryFixture
import org.vehicoule.engine.library.track
import org.vehicoule.engine.online.OnlineHarness
import org.vehicoule.engine.online.awaitFirst
import org.vehicoule.engine.online.bridgePluginJs
import org.vehicoule.engine.online.callsTo
import org.vehicoule.engine.online.install
import org.vehicoule.engine.online.likeTitle
import org.vehicoule.engine.online.openAudioJson
import org.vehicoule.engine.online.playAndAwaitSettled
import org.vehicoule.engine.online.routeMethod
import org.vehicoule.engine.plugins.FakeReply

/** What SQLite says when it cannot write any more. */
private const val FULL = "Error code: 13, message: database or disk is full"

/** Reads as before, and refuses the writes that hold [what]. */
private class FullDriver(
    val inner: SqlDriver,
    private val what: String,
    private val refused: MutableList<String>,
    private val times: Int,
) : SqlDriver by inner {
    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        if (what !in sql || refused.size >= times)
            return inner.execute(identifier, sql, parameters, binders)
        refused += sql
        throw RuntimeException(FULL)
    }
}

/** The writes that were refused while [block] ran. */
internal suspend fun Database.whileFull(
    what: String = "",
    times: Int = Int.MAX_VALUE,
    block: suspend () -> Unit,
): List<String> {
    val field = Database::class.java.getDeclaredField("driver").apply { isAccessible = true }
    val refused = CopyOnWriteArrayList<String>()
    use {
        field.set(
            this@whileFull,
            FullDriver(field.get(this@whileFull) as SqlDriver, what, refused, times),
        )
    }
    try {
        block()
    } finally {
        use { field.set(this@whileFull, (field.get(this@whileFull) as FullDriver).inner) }
    }
    return refused
}

/** Nothing can be read while [block] runs, but by what also writes and by the first [reads]. */
internal suspend fun Database.whileUnreadable(reads: Int = 0, block: suspend () -> Unit) {
    read {}
    val left = AtomicInteger(reads)
    val field = Database::class.java.getDeclaredField("reader").apply { isAccessible = true }
    val reader = field.get(this) as SqlDriver
    val broken =
        object : SqlDriver by reader {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                if (left.getAndDecrement() <= 0) throw RuntimeException("cannot read")
                return reader.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
    field.set(this, broken)
    try {
        block()
    } finally {
        field.set(this, reader)
    }
}

class FullDiskTest {
    private val full = Answer.Failed(Problem.NO_SPACE)
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    @Test
    fun `SQLite on a full disk is recognised, and what was there stays`() = runBlocking {
        val fixture = LibraryFixture()
        val library = fixture.library
        val kept = library.makeList(Universe.MUSIC, "Kept")
        // The file may not grow any more, which SQLite reports like a full disk.
        val field = Database::class.java.getDeclaredField("driver").apply { isAccessible = true }
        fixture.database.use {
            (field.get(fixture.database) as SqlDriver).executeQuery(
                null,
                "PRAGMA max_page_count = 1",
                { QueryResult.Value(it.next().value) },
                0,
            )
        }
        val long = "x".repeat(1_000_000)
        val error =
            assertFailsWith<RuntimeException> {
                fixture.database.use { listsQueries.renameList(long, 1, kept.value) }
            }
        assertTrue(error.isDiskFull(), error.message)
        assertEquals("Kept", library.lists(Universe.MUSIC).first().single().title)
        // The room that was left is soon used.
        val answers =
            generateSequence(0) { it + 1 }
                .take(100)
                .map { runBlocking { library.createList(Universe.MUSIC, long) } }
        assertEquals(full, answers.firstOrNull { it is Answer.Failed })
        fixture.close()
    }

    @Test
    fun `every edit says that there is no space`() = runBlocking {
        env.folders.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
        env.run {
            install(bridgePluginJs("north"))
            val song = track("song")
            val list = library.makeList(Universe.MUSIC, "Mine", listOf(song, song))
            val entry = library.entries(list).first().first().id
            val dark = Preferences(theme = Theme.DARK)
            val edits =
                mapOf<String, suspend () -> Answer<Any>>(
                    "save" to { library.save(listOf(song), true) },
                    "like" to { library.like(song, true) },
                    "finish" to { library.finish(listOf(song), true) },
                    "createList" to { library.createList(Universe.MUSIC, "Other") },
                    "renameList" to { library.renameList(list, "Other") },
                    "addToList" to { library.addToList(list, listOf(song)) },
                    "moveInList" to { library.moveInList(entry, null) },
                    "removeFromList" to { library.removeFromList(setOf<EntryId>(entry)) },
                    "pin" to { library.pin(song, true) },
                    "pinList" to { library.pinList(list, true) },
                    "deleteList" to { library.deleteList(list) },
                    "clearHistory" to { library.clearHistory(Universe.MUSIC) },
                    "addFolder" to { library.addFolder("/m", "Music") },
                    "removeFolder" to { library.removeFolder("/m") },
                    "enable" to { plugins.enable("north", false) },
                    "order" to { plugins.order(listOf("north")) },
                    "remove" to { plugins.remove("north") },
                    "removeCatalogue" to { plugins.removeCatalogue("https://a.example/c.json") },
                    "settings" to { settings.set(dark) },
                )
            env.database.whileFull {
                for ((name, edit) in edits) assertEquals(full, withTimeout(5_000) { edit() }, name)
            }
            assertEquals(Theme.SYSTEM, settings.values.value.theme)

            // With space again, all of them pass.
            for ((name, edit) in edits) assertIs<Answer.Ok<Any>>(edit(), name)
            assertEquals(dark, settings.values.value)
        }
    }

    @Test
    fun `a scan says that there is no space, and the next one finds the songs`() = runBlocking {
        env.run {
            assertEquals(Answer.Ok(Unit), library.addFolder("/m", "Music"))
            env.folders.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
            // The song needs space, but not to write that the scan failed.
            env.database.whileFull("INSERT") { assertEquals(full, library.scan()) }
            library.folders.awaitFirst { it.single().state == FolderState.FAILED }
            assertEquals(Answer.Ok(Unit), library.scan())
            library.folders.awaitFirst { it.single().files == 1 }
        }
    }

    @Test
    fun `what plugins bring is still given when it cannot be remembered`() = runBlocking {
        fun song(id: String, title: String) =
            """{"id":"$id","universe":"music","kind":"track","title":"$title","creators":[{"name":"Ana"}],"durationMs":180000}"""
        env.http.routeMethod("north", "search") { body ->
            val title = body.likeTitle()
            FakeReply.text("""{"items":[${song(title.last().toString(), title)}]}""")
        }
        env.http.routeMethod("north", "open") {
            FakeReply.text(openAudioJson("https://north.example/a.mp3"))
        }
        env.http.routeMethod("north", "browse") {
            FakeReply.text("""{"rows":[{"title":"Picks","items":[${song("9", "Pick")}]}]}""")
        }
        env.http.routeMethod("north", "lyrics") {
            FakeReply.text(
                """[{"title":"Track 1","creators":["Ana"],"durationMs":180000,"plain":"Words"}]""",
            )
        }
        env.network.connection.value = Connection.NONE
        env.run {
            val (one, two) = listOf("1", "2").map { track(it, creators = listOf(Creator("Ana"))) }
            library.save(listOf(one, two), true)
            install(
                bridgePluginJs("north", methods = listOf("search", "open", "browse", "lyrics")),
            )
            val refused =
                env.database.whileFull {
                    playAndAwaitSettled(one).let { assertEquals(Status.PLAYING, it.status, "$it") }
                    assertEquals(Answer.Ok(Lyrics.Plain("Words")), online.lyrics(one))
                    val page = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                    assertEquals("Pick", page.rows.single().items.single().title)
                    // Looks for both in the background, once the network is back.
                    env.network.connection.value = Connection.FREE
                    withTimeout(5_000) {
                        while (env.http.callsTo("https://north.example/search").size < 3) delay(10)
                    }
                    delay(200)
                }
            for (table in listOf("source", "lyrics", "page")) assertTrue(
                refused.any { Regex("(INTO|FROM) $table\\b") in it },
                "$table in $refused",
            )

            // It did not stop the search in the background for good.
            env.network.connection.value = Connection.NONE
            delay(100)
            env.network.connection.value = Connection.FREE
            library.marks.awaitFirst { one.id !in it.unavailable && two.id !in it.unavailable }
        }
    }
}
