package org.vehicoule.engine.backup

import java.io.File
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.DiskFull
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.makeList
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent
import org.vehicoule.engine.sharing.dumpOf
import org.vehicoule.engine.sharing.ok

/** Rule 10: first a copy of what is there, then everything at once or nothing. */
class AllOrNothingTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    private val copyName = Regex("backup-.+\\.json\\.gz")

    private suspend fun copies() = other.backups.list().keys.filter(copyName::matches)

    @Test
    fun `cleaning downloads cannot count or erase a safety copy`() = runBlocking {
        val backup = filled()
        other.run {
            own()
            other.downloads.write("track").use { it.write(byteArrayOf(1)) }
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            assertEquals(mapOf("track" to 1L), other.downloads.list())
            other.downloads.delete("track")
            val copy = checkNotNull(other.backups.read(copies().single()))
            assertEquals(1, settings.readBackup(copy).ok().lists)
        }
    }

    @Test
    fun `a stopped clock still keeps three distinct copies and never writes to downloads`() =
        runBlocking {
            val db = Database(other.library.path)
            try {
                val store = BackupStore(db, other.backups) { 123L }
                val empty = store.backup()
                assertIs<Answer.Failed>(BackupStore(db, null) { 123L }.restore(empty))
                repeat(5) { assertEquals(Answer.Ok(Unit), store.restore(empty)) }
                assertEquals(
                    setOf("backup-125.json.gz", "backup-126.json.gz", "backup-127.json.gz"),
                    copies().toSet(),
                )
                assertEquals(emptyMap(), other.downloads.list())
            } finally {
                db.close()
            }
        }

    @Test
    fun `cancellation inside the write transaction rolls back and keeps a whole copy`() =
        runBlocking {
            val backup = filled()
            other.run { own() }
            other.sql(
                "CREATE TRIGGER slow BEFORE INSERT ON item BEGIN " +
                    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000) SELECT count(*) FROM n; END",
            )
            val before = other.dump()
            val db = Database(other.library.path)
            try {
                val store = BackupStore(db, other.backups, System::currentTimeMillis)
                SqliteDriver(other.library.path) {}
                    .use { probe ->
                        val job = async(Dispatchers.Default) { store.restore(backup) }
                        while (job.isActive && copies().isEmpty()) yield()
                        // This is the only writer after the copy has been renamed.
                        while (job.isActive) {
                            try {
                                probe.execute(null, "BEGIN IMMEDIATE", 0)
                            } catch (_: RuntimeException) {
                                break
                            }
                            probe.execute(null, "ROLLBACK", 0)
                            yield()
                        }
                        assertTrue(job.isActive)
                        job.cancelAndJoin()
                    }
                assertSameContent(before, other.dump())
                assertEquals(
                    1,
                    store
                        .readBackup(checkNotNull(other.backups.read(copies().single())))
                        .ok()
                        .lists,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun `an unreadable local snapshot cannot replace a good safety copy`() = runBlocking {
        val backup = filled()
        other.run {
            own()
            assertEquals(Answer.Ok(Unit), settings.restore(settings.backup()))
        }
        val good = copies()
        val before = other.dump()
        val db = Database(other.library.path)
        try {
            // Clock jumps back more than a day between making the safety copy and verifying it.
            var calls = 0
            val store =
                BackupStore(db, other.backups) {
                    if (++calls <= 3) System.currentTimeMillis() else 0L
                }
            assertIs<Answer.Failed>(store.restore(backup))
            assertSameContent(before, other.dump())
            assertEquals(good, copies())
        } finally {
            db.close()
        }
    }

    private suspend fun filled(): ByteArray {
        phone.fill()
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        return backup
    }

    /** Something of its own, to lose. */
    private suspend fun LocalEngine.own(title: String = "Mine") =
        library.makeList(
            Universe.MUSIC,
            title,
            listOf(online("own $title", "Own song of $title")),
        )

    @Test
    fun `the state before is kept in the folder of the app`() = runBlocking {
        val backup = filled()
        other.run {
            own()
            val before = other.whatTheUserHas()
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            assertNotEquals(before, other.whatTheUserHas())
            val copy = checkNotNull(other.backups.read(copies().single()))
            assertEquals(1, settings.readBackup(copy).ok().lists)
            // It is a real backup: another device gets the old state from it.
            val third = Phone()
            try {
                third.run { assertEquals(Answer.Ok(Unit), settings.restore(copy)) }
                assertSameContent(before, third.whatTheUserHas())
            } finally {
                third.close()
            }
        }
    }

    @Test
    fun `the last three are kept, and no other file is touched`() = runBlocking {
        val backup = filled()
        other.run {
            for (name in listOf("song.webm", "backup.txt")) other.backups.write(name).use {
                it.write(byteArrayOf(1, 2, 3))
            }
            repeat(6) { n ->
                own("List $n")
                assertEquals(Answer.Ok(Unit), settings.restore(backup))
            }
            val lists =
                copies().map {
                    settings.readBackup(checkNotNull(other.backups.read(it))).ok().lists
                }
            // Each is one list richer, plus the two that the first restore brought.
            assertEquals(listOf(6, 7, 8), lists.sorted())
            val rest = other.backups.list().filterKeys { !copyName.matches(it) }
            assertEquals(mapOf("song.webm" to 3L, "backup.txt" to 3L), rest)
        }
    }

    @Test
    fun `without its copy nothing is restored`() = runBlocking {
        val backup = filled()
        other.run {
            own()
            assertEquals(Answer.Ok(Unit), settings.restore(settings.backup()))
            val copies = copies().toSet()
            assertEquals(1, copies.size)
            val before = other.dump()
            for (step in listOf("open", "write", "sync", "rename")) {
                var reached = false
                val full = RuntimeException("database or disk is full")
                for (error in listOf(DiskFull(), full, IOException("broken"))) {
                    other.backups.onStep = {
                        if (it == step) {
                            reached = true
                            throw error
                        }
                    }
                    val answer = assertIs<Answer.Failed>(settings.restore(backup), step)
                    if (error !is IOException) assertEquals(Problem.NO_SPACE, answer.problem, step)
                    other.backups.heal()
                    assertSameContent(before, other.dump(), step)
                    // No half copy that looks like a whole one, and the earlier one is still there.
                    assertEquals(copies, copies().toSet(), step)
                    for (name in copies()) assertIs<Answer.Ok<*>>(
                        settings.readBackup(checkNotNull(other.backups.read(name))),
                    )
                }
                assertTrue(reached, "the copy is made without '$step'")
            }
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
        }
    }

    @Test
    fun `the power is cut at any step of the copy`() = runBlocking {
        val backup = filled()
        other.run { own() }
        var cut = 0
        var interrupted = true
        while (interrupted) {
            val before = other.whatTheUserHas()
            lateinit var answer: Answer<Unit>
            other.run {
                other.backups.heal()
                other.backups.cutAt = cut++
                answer = settings.restore(backup)
                interrupted = other.backups.isCut
                other.backups.heal()
            }
            // The next start finds the old library or the whole new one, and copies that are whole.
            if (answer is Answer.Failed)
                assertSameContent(before, other.whatTheUserHas(), "step $cut")
            else assertTrue(other.whatTheUserHas().getValue("lists").size == 3, "step $cut")
            other.run {
                for (name in copies()) assertIs<Answer.Ok<*>>(
                    settings.readBackup(checkNotNull(other.backups.read(name))),
                    name,
                )
            }
        }
        assertTrue(cut > 4, "the copy took ${cut - 1} steps")
        // The first restore without a cut leaves nothing half written behind.
        assertEquals(copies().toSet(), other.backups.list().keys)
    }

    @Test
    fun `an error in any table undoes them all`() = runBlocking {
        val backup = filled()
        other.run { own() }
        for (table in
            listOf(
                "item",
                "creator",
                "code",
                "mark",
                "progress",
                "play",
                "user_list",
                "user_list_entry",
                "merged",
                "source",
                "unmatched",
                "restored",
            )) {
            other.sql(
                "CREATE TRIGGER broken BEFORE INSERT ON $table BEGIN SELECT raise(ABORT, 'broken'); END",
            )
            other.run {
                val before = other.dump()
                assertIs<Answer.Failed>(settings.restore(backup), table)
                assertSameContent(before, other.dump(), table)
            }
            other.sql("DROP TRIGGER broken")
        }
        other.run { assertEquals(Answer.Ok(Unit), settings.restore(backup)) }
        assertEquals(3, other.whatTheUserHas().getValue("lists").size)
    }

    @Test
    fun `the power is cut while the library is written`() = runBlocking {
        phone.fill()
        repeat(30) { phone.play(ItemId("a-film"), 1_600_000_000_000 + it) }
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        other.run { own() }
        // Slow enough to look at the disk between any two plays, even where the disk is slower.
        other.sql(
            "CREATE TRIGGER slow BEFORE INSERT ON play BEGIN " +
                "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000) " +
                "SELECT count(*) FROM n; END",
        )
        val states = mutableListOf<File>()
        lateinit var before: Map<String, List<String>>
        lateinit var after: Map<String, List<String>>
        other.run {
            before = other.dump()
            coroutineScope {
                val restore = async(Dispatchers.Default) { settings.restore(backup) }
                while (restore.isActive) states += snapshot(states.size)
                assertEquals(Answer.Ok(Unit), restore.await())
            }
            after = other.dump()
        }
        assertNotEquals(before, after)
        assertTrue(states.size > 10, "only ${states.size} looks")
        for (state in states) {
            val found = dumpOf(state)
            if (found != before) assertSameContent(after, found, state.parentFile.name)
        }
    }

    /** What the disk holds now, as a power cut would leave it. */
    private fun snapshot(number: Int): File {
        val folder = File(other.folder, "cut-$number").apply { mkdirs() }
        // The library itself first: while it is this small, writes only go to the second file.
        for (name in listOf("library.db", "library.db-wal")) {
            val file = File(other.folder, name)
            if (file.exists()) file.copyTo(File(folder, name))
        }
        return File(folder, "library.db")
    }
}
