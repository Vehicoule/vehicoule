package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Parent
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Tags
import org.vehicoule.engine.itemId
import org.vehicoule.engine.library.track
import org.vehicoule.engine.makeList
import org.vehicoule.engine.merge
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent
import org.vehicoule.engine.sharing.ok

/** Rule 12: the second time, not one row of not one table changes. */
class RestoreTwiceTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    private suspend fun LocalEngine.restore(backup: ByteArray) =
        assertEquals(Answer.Ok(Unit), settings.restore(backup))

    private suspend fun Phone.backup(): ByteArray {
        lateinit var backup: ByteArray
        run { backup = settings.backup() }
        return backup
    }

    /** Restores once more, in the same run and after a restart. */
    private suspend fun Phone.assertNothingMore(backup: ByteArray) {
        lateinit var once: Map<String, List<String>>
        run {
            once = dump()
            restore(backup)
            assertSameContent(once, dump(), "the second time")
        }
        run {
            restore(backup)
            assertSameContent(once, dump(), "after a restart")
        }
    }

    @Test
    fun `on an empty device`() = runBlocking {
        phone.fill()
        val backup = phone.backup()
        other.run {
            val empty = other.dump()
            restore(backup)
            assertNotEquals(empty, other.dump())
        }
        other.assertNothingMore(backup)
    }

    @Test
    fun `on the device it comes from, the first time already`() = runBlocking {
        phone.fill()
        val backup = phone.backup()
        phone.run {
            assertTrue(settings.readBackup(backup).ok().items > 0)
            val before = phone.dump()
            restore(backup)
            // Whether an online item waits for a file is ours to note. One that has its file does
            // not.
            assertSameContent(before, phone.dump(), except = setOf("restored"))
        }
        val waiting = "SELECT item_id FROM restored WHERE item_id IN (SELECT item_id FROM file)"
        assertEquals(emptyList(), phone.rows(waiting))
        phone.assertNothingMore(backup)
    }

    @Test
    fun `on a device with a library of its own`() = runBlocking {
        phone.fill()
        val backup = phone.backup()
        other.folders.put("/m", "1.mp3", Tags("Own file", "Olof Lind", durationMs = 90_000))
        other.run {
            library.addFolder("/m", "Music")
            val same = online("t1", "Lumière")
            library.save(listOf(same, online("own", "Only here")), true)
            library.makeList(Universe.MUSIC, "Evenings", listOf(same, same))
            library.like(track("mine", "帰り道 (my own)"), true)
            // The one it has in the same place has another ID.
            other.sql("INSERT INTO source VALUES ('north', 't2', 'mine', 'user')")
            restore(backup)
        }
        assertEquals(3, other.whatTheUserHas().getValue("lists").size)
        other.assertNothingMore(backup)
    }

    @Test
    fun `two separate items found at one source stay separate in both orders`() = runBlocking {
        phone.run {
            library.makeList(Universe.MUSIC, "Pair", listOf(track("a", "One"), track("b", "Two")))
        }
        for (id in listOf("a", "b")) phone.sql(
            "INSERT INTO source VALUES ('north','same',?,'match')",
            id,
        )
        val backup = phone.backup()
        other.run { restore(backup) }
        assertSameContent(phone.whatTheUserHas(), other.whatTheUserHas())
        other.assertNothingMore(backup)
        val back = other.backup()
        phone.run { restore(back) }
        assertSameContent(other.whatTheUserHas(), phone.whatTheUserHas())
    }

    @Test
    fun `an existing ID wins over a conflicting source without taking it from its owner`() =
        runBlocking {
            phone.run { library.like(track("a", "One"), true) }
            phone.sql("INSERT INTO source VALUES ('north','claimed','a','origin')")
            val backup = phone.backup()
            other.run {
                library.save(listOf(track("a", "Mine"), track("b", "Owner")), true)
                other.sql("INSERT INTO source VALUES ('north','claimed','b','match')")
                restore(backup)
                assertEquals(
                    listOf("a"),
                    other.rows("SELECT item_id FROM mark WHERE liked_at_ms IS NOT NULL"),
                )
                // Two items may be found in the same place: each keeps it.
                assertEquals(
                    listOf("a", "b"),
                    other.rows("SELECT item_id FROM source ORDER BY item_id"),
                )
            }
            other.assertNothingMore(backup)
        }

    @Test
    fun `a local entry ID cannot be reused for another list or another item`() = runBlocking {
        phone.run {
            library.makeList(Universe.MUSIC, "First", listOf(track("one", "One")))
            library.makeList(Universe.MUSIC, "Second", listOf(track("two", "Two")))
        }
        val original = phone.backup()
        other.run { restore(original) }
        val before = other.dump()
        for (field in listOf("item_id", "list_id")) {
            phone.sql(
                "UPDATE user_list_entry SET $field = (SELECT $field FROM user_list_entry WHERE item_id = 'two') WHERE item_id = 'one'",
            )
            val bad = phone.backup()
            other.run { assertIs<Answer.Failed>(settings.restore(bad)) }
            assertSameContent(before, other.dump())
            phone.sql(
                "UPDATE user_list_entry SET item_id = 'one' WHERE list_id = (SELECT id FROM user_list WHERE title = 'First')",
            )
        }
    }

    @Test
    fun `after items joined files of the device`() = runBlocking {
        phone.fill()
        val backup = phone.backup()
        other.run { restore(backup) }
        val songs = other.whatTheUserHas()
        other.folders.put(
            "/m",
            "1.mp3",
            Tags("Lumiere", "Ana Ferreira", durationMs = 201_500),
        )
        other.folders.put("/m", "2.mp3", Tags("帰り道", "藤井 春", durationMs = 176_000))
        other.run { library.addFolder("/m", "Music") }
        // Both really joined: their IDs lead to the files.
        assertEquals(
            listOf("2"),
            other.rows(
                "SELECT count(*) FROM merged JOIN file USING (item_id) WHERE merged.id != 'joined-id'",
            ),
        )
        assertEquals(
            songs.getValue("entries").size,
            other.whatTheUserHas().getValue("entries").size,
        )
        other.assertNothingMore(backup)
    }

    @Test
    fun `after two items of the backup joined each other`() = runBlocking {
        val north = online("t1", "Lumière")
        val south = online("77", "Lumiere", 202_000, plugin = "south")
        phone.run {
            library.like(north, true)
            library.makeList(Universe.MUSIC, "Both", listOf(north, south))
        }
        phone.play(north.id, 1_000)
        phone.play(south.id, 1_000)
        phone.play(south.id, 2_000)
        val backup = phone.backup()
        other.run { restore(backup) }
        val db = Database(other.library.path)
        try {
            assertTrue(db.use { merge(north.id, south.id) })
        } finally {
            db.close()
        }
        assertEquals(listOf("1"), other.rows("SELECT count(*) FROM item"))
        other.run { restore(backup) }
        other.assertNothingMore(backup)
        val entries = other.whatTheUserHas().getValue("entries")
        assertEquals(2, entries.size)
        assertEquals(
            listOf("1000", "2000"),
            other.rows("SELECT DISTINCT started_at_ms FROM play").sorted(),
        )
    }

    @Test
    fun `backups from before and after a join preserve local entries in either order`() =
        runBlocking {
            val a = online("a", "One")
            val b = online("b", "Two")
            phone.run { library.makeList(Universe.MUSIC, "Pair", listOf(a, b)) }
            val before = phone.backup()
            val db = Database(phone.library.path)
            try {
                assertTrue(db.use { merge(a.id, b.id) })
            } finally {
                db.close()
            }
            val after = phone.backup()
            for ((first, second) in listOf(before to after, after to before)) {
                val target = Phone()
                try {
                    target.run {
                        restore(first)
                        val entries = target.whatTheUserHas().getValue("entries")
                        restore(second)
                        assertEquals(entries, target.whatTheUserHas().getValue("entries"))
                    }
                    target.assertNothingMore(first)
                    target.assertNothingMore(second)
                } finally {
                    target.close()
                }
            }
        }

    @Test
    fun `there and back again`() = runBlocking {
        phone.fill()
        val there = phone.backup()
        other.folders.put("/m", "1.mp3", Tags("Lumiere", "Ana Ferreira", durationMs = 201_500))
        other.run {
            library.addFolder("/m", "Music")
            restore(there)
        }
        // The song now has the ID of the file of the other device.
        val song = online("t1", "Lumière").id.value
        val joined = other.rows("SELECT item_id FROM merged WHERE id = '$song'")
        assertEquals(other.rows("SELECT item_id FROM file"), joined)
        val back = other.backup()
        val before = phone.whatTheUserHas()
        phone.run { restore(back) }
        val after = phone.whatTheUserHas()
        for (name in listOf("items", "plays", "progress", "lists", "entries")) assertEquals(
            before[name],
            after[name],
            name,
        )
        assertTrue(after.getValue("marks").size == before.getValue("marks").size)
        phone.assertNothingMore(back)
        phone.assertNothingMore(there)
        other.assertNothingMore(there)
    }

    @Test
    fun `restoring twice does not put a file in an album its tags do not name`() = runBlocking {
        val album = Source("north", "low-tide")
        val song = online("t1", "Lumière").copy(parent = Parent("Low Tide", itemId(album), album))
        lateinit var backup: ByteArray
        phone.run {
            library.like(song, true)
            backup = settings.backup()
        }
        other.folders.put("/m", "1.mp3", Tags("Lumière", "Ana Ferreira", durationMs = 201_000))
        other.run {
            library.addFolder("/m", "Music")
            val file = tracks().single().id
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            // The song of the backup became the file, which still has no album.
            assertEquals(
                listOf(file.value),
                other.rows("SELECT id FROM item WHERE kind = 'track' AND parent_id IS NULL"),
            )
            val once = other.dump()
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            assertSameContent(once, other.dump(), "the second time")
        }
    }

    @Test
    fun `a song known without its album gets the one of the backup`() = runBlocking {
        val album = Source("north", "low-tide")
        val song = online("t1", "Lumière")
        lateinit var backup: ByteArray
        phone.run {
            library.like(song.copy(parent = Parent("Low Tide", itemId(album), album)), true)
            backup = settings.backup()
        }
        other.run {
            library.like(song, true)
            restore(backup)
            assertEquals(
                listOf("Low Tide ${itemId(album).value}"),
                other.rows(
                    "SELECT parent_title || ' ' || parent_id FROM item WHERE kind = 'track'",
                ),
            )
        }
    }
}
