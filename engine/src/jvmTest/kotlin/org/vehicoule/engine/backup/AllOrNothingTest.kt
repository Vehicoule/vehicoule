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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.DiskFull
import org.vehicoule.engine.LocalEngine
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

    private suspend fun copies() = other.files.list().keys.filter(copyName::matches)

    private suspend fun filled(): ByteArray {
        phone.fill()
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        return backup
    }

    /** Something of its own, to lose. */
    private suspend fun LocalEngine.own(title: String = "Mine") =
        library.createList(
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
            val copy = checkNotNull(other.files.read(copies().single()))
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
            for (name in listOf("song.webm", "backup.txt")) other.files.write(name).use {
                it.write(byteArrayOf(1, 2, 3))
            }
            repeat(6) { n ->
                own("List $n")
                assertEquals(Answer.Ok(Unit), settings.restore(backup))
            }
            val lists =
                copies().map {
                    settings.readBackup(checkNotNull(other.files.read(it))).ok().lists
                }
            // Each is one list richer, plus the two that the first restore brought.
            assertEquals(listOf(6, 7, 8), lists.sorted())
            val rest = other.files.list().filterKeys { !copyName.matches(it) }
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
                for (error in listOf(DiskFull(), IOException("broken"))) {
                    other.files.onStep = {
                        if (it == step) {
                            reached = true
                            throw error
                        }
                    }
                    val answer = assertIs<Answer.Failed>(settings.restore(backup), step)
                    if (error is DiskFull) assertEquals(Problem.NO_SPACE, answer.problem, step)
                    other.files.heal()
                    assertSameContent(before, other.dump(), step)
                    // No half copy that looks like a whole one, and the earlier one is still there.
                    assertEquals(copies, copies().toSet(), step)
                    for (name in copies()) assertIs<Answer.Ok<*>>(
                        settings.readBackup(checkNotNull(other.files.read(name))),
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
                other.files.heal()
                other.files.cutAt = cut++
                answer = settings.restore(backup)
                interrupted = other.files.isCut
                other.files.heal()
            }
            // The next start finds the old library or the whole new one, and copies that are whole.
            if (answer is Answer.Failed)
                assertSameContent(before, other.whatTheUserHas(), "step $cut")
            else assertTrue(other.whatTheUserHas().getValue("lists").size == 3, "step $cut")
            other.run {
                for (name in copies()) assertIs<Answer.Ok<*>>(
                    settings.readBackup(checkNotNull(other.files.read(name))),
                    name,
                )
            }
        }
        assertTrue(cut > 4, "the copy took ${cut - 1} steps")
        // The first restore without a cut leaves nothing half written behind.
        assertEquals(copies().toSet(), other.files.list().keys)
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
        // Slow enough to look at the disk between any two plays.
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
