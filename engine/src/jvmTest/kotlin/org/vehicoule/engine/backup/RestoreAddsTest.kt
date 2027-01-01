package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.library.track
import org.vehicoule.engine.makeList
import org.vehicoule.engine.sharing.Phone

/** Rule 11: restoring adds to what is there. Nothing the user has is lost, renamed or moved. */
class RestoreAddsTest {
    private val phone = Phone()
    private val song = online("t1", "Lumière")

    @AfterTest fun clean() = phone.close()

    private suspend fun LocalEngine.restore(backup: ByteArray) =
        assertEquals(Answer.Ok(Unit), settings.restore(backup))

    /** What another device, prepared by [content], would have saved. */
    private suspend fun backupOf(
        content: suspend LocalEngine.(Phone) -> Unit,
        rows: (Phone) -> Unit = {},
    ): ByteArray {
        val other = Phone()
        try {
            lateinit var backup: ByteArray
            other.run { content(other) }
            rows(other)
            other.run { backup = settings.backup() }
            return backup
        } finally {
            other.close()
        }
    }

    private fun marks(phone: Phone) =
        phone.rows(
            "SELECT json_array(saved_at_ms, liked_at_ms, finished_at_ms) FROM mark WHERE item_id = '${song.id.value}'",
        )

    @Test
    fun `marks keep the oldest date, whoever has it, and none is taken away`() = runBlocking {
        val backup =
            backupOf({ library.save(listOf(song), true) }) {
                it.sql("UPDATE mark SET saved_at_ms = 50, liked_at_ms = 10, finished_at_ms = NULL")
            }
        phone.run { library.save(listOf(song), true) }
        phone.sql("UPDATE mark SET saved_at_ms = 20, liked_at_ms = 30, finished_at_ms = 40")
        phone.run { restore(backup) }
        assertEquals(listOf("[20,10,40]"), marks(phone))
    }

    @Test
    fun `progress keeps the latest place, whoever has it`() = runBlocking {
        val later = online("t2", "Harbour Lights")
        suspend fun LocalEngine.both() = library.save(listOf(song, later), true)
        val backup =
            backupOf({ both() }) {
                it.progress(song.id, 1_000, 10, at = 100)
                it.progress(later.id, 2_000, 20, at = 300)
            }
        phone.run { both() }
        phone.progress(song.id, 3_000, 30, at = 200)
        phone.progress(later.id, 4_000, 40, at = 200)
        phone.run { restore(backup) }
        assertEquals(
            listOf("[2000,0.2,300]", "[3000,0.3,200]"),
            phone
                .rows("SELECT json_array(position_ms, fraction, updated_at_ms) FROM progress")
                .sorted(),
        )
    }

    @Test
    fun `a play is the same when its item and its start are`() = runBlocking {
        val backup =
            backupOf({ library.like(song, true) }) {
                it.play(song.id, 1_000)
                it.play(song.id, 2_000)
            }
        phone.run { library.like(song, true) }
        phone.play(song.id, 2_000)
        phone.play(song.id, 3_000)
        phone.run {
            restore(backup)
            val history = library.history(Universe.MUSIC).first()
            assertEquals(listOf(3_000L, 2_000L, 1_000L), history.map { it.atMs })
            assertEquals(setOf(song.id), history.map { it.item.id }.toSet())
        }
    }

    @Test
    fun `restoring brings back plays older than the last history clear`() = runBlocking {
        val backup =
            backupOf({ library.like(song, true) }) {
                it.play(song.id, 1_000)
            }
        phone.run { library.like(song, true) }
        phone.play(song.id, 2_000)
        phone.run {
            library.clearHistory(Universe.MUSIC)
            assertEquals(emptyList(), library.history(Universe.MUSIC).first())
            restore(backup)
            val history = library.history(Universe.MUSIC).first()
            assertEquals(listOf(1_000L), history.map { it.atMs })
            assertEquals(listOf(song.id), history.map { it.item.id })
        }
    }

    @Test
    fun `a list that exists keeps its title and its order, and what is missing goes last`() =
        runBlocking {
            val songs = (0..4).map { online("t$it", "Song $it") }
            phone.run {
                val list = library.makeList(Universe.MUSIC, "Old title", songs.take(4))
                val entries = library.entries(list).first().map { it.id }
                val backup = settings.backup()
                library.renameList(list, "New title")
                library.moveInList(entries[2], before = entries[0])
                library.removeFromList(setOf(entries[1], entries[3]))
                library.addToList(list, listOf(songs[4]))
                val added = library.entries(list).first().last()
                assertEquals(songs[4].id, added.item.id)

                restore(backup)
                val lists = library.lists(Universe.MUSIC).first()
                assertEquals(listOf(list to "New title"), lists.map { it.id to it.title })
                val now = library.entries(list).first().map { it.id }
                assertEquals(listOf(entries[2], entries[0], added.id, entries[1], entries[3]), now)
            }
        }

    @Test
    fun `what an item says about itself here stays`() = runBlocking {
        val backup =
            backupOf({
                library.like(track(song.id.value, "Lumière (old name)", durationMs = 5_000), true)
            })
        phone.run {
            library.save(listOf(song), true)
            restore(backup)
        }
        assertEquals(
            listOf("[\"Lumière\",201000]"),
            phone.rows("SELECT json_array(title, duration_ms) FROM item"),
        )
        // It did go in.
        assertEquals(listOf("1"), phone.rows("SELECT count(*) FROM mark WHERE liked_at_ms > 0"))
    }

    @Test
    fun `an item that opens in the same place here is that item`() = runBlocking {
        val backup =
            backupOf({
                library.like(song, true)
                library.makeList(Universe.MUSIC, "Theirs", listOf(song))
            }) {
                it.play(song.id, 1_000)
            }
        // Here it was a song of its own, found later with the same plugin.
        val mine = track("mine", "Lumiere", durationMs = 202_000)
        phone.run { library.save(listOf(mine), true) }
        phone.sql("INSERT INTO source VALUES ('north', 't1', 'mine', 'match')")
        phone.run {
            restore(backup)
            assertEquals(listOf(mine.id), tracks().map { it.id })
        }
        assertEquals(listOf("mine"), phone.rows("SELECT id FROM item"))
        assertEquals(listOf("mine"), phone.rows("SELECT item_id FROM mark WHERE liked_at_ms > 0"))
        assertEquals(listOf("mine"), phone.rows("SELECT item_id FROM play"))
        assertEquals(listOf("mine"), phone.rows("SELECT item_id FROM user_list_entry"))
    }

    @Test
    fun `an item that joined another there is still the one of here`() = runBlocking {
        // There, the song of the plugin joined a file, whose ID is random.
        val backup =
            backupOf({ library.like(track("their-file", "Lumière"), true) }) {
                it.sql("INSERT INTO merged(id, item_id) VALUES (?, 'their-file')", song.id.value)
                it.play(ItemId("their-file"), 1_000)
            }
        phone.run {
            library.save(listOf(song.copy(source = null)), true)
            restore(backup)
        }
        assertEquals(listOf(song.id.value), phone.rows("SELECT id FROM item"))
        assertEquals(listOf(song.id.value), phone.rows("SELECT item_id FROM play"))
        assertEquals(
            listOf(song.id.value),
            phone.rows("SELECT item_id FROM mark WHERE liked_at_ms > 0 AND saved_at_ms > 0"),
        )
    }

    @Test
    fun `an item that joined another here is that other`() = runBlocking {
        val backup = backupOf({ library.like(song, true) }) { it.play(song.id, 1_000) }
        phone.run { library.save(listOf(track("my-file", "Lumière")), true) }
        phone.sql("INSERT INTO merged(id, item_id) VALUES (?, 'my-file')", song.id.value)
        phone.run { restore(backup) }
        assertEquals(listOf("my-file"), phone.rows("SELECT id FROM item"))
        assertEquals(listOf("my-file"), phone.rows("SELECT item_id FROM play"))
        assertEquals(
            listOf("my-file"),
            phone.rows("SELECT item_id FROM mark WHERE liked_at_ms > 0"),
        )
    }

    @Test
    fun `what was refused is not asked again`() = runBlocking {
        val backup =
            backupOf({ library.like(song, true) }) {
                it.sql("INSERT INTO unmatched VALUES (?, 'south', NULL, 1, 5)", song.id.value)
            }
        phone.run { restore(backup) }
        assertEquals(
            listOf("[\"${song.id.value}\",\"south\",1]"),
            phone.rows("SELECT json_array(item_id, plugin_id, refused) FROM unmatched"),
        )
    }

    @Test
    fun `a full library loses nothing to the one of another device`() = runBlocking {
        val other = Phone()
        try {
            other.fill()
            lateinit var backup: ByteArray
            other.run { backup = settings.backup() }
            val mine = online("own", "Only here")
            phone.run {
                library.like(mine, true)
                library.like(song, true)
                library.finish(listOf(mine), true)
                library.makeList(Universe.MUSIC, "Evenings", listOf(mine, song, mine))
            }
            phone.play(mine.id, 1_700_000_000_001)
            phone.progress(mine.id, 5_000, 50, at = 5)
            // Dates of a mark may become older, the rest stays to the letter.
            phone.sql(
                "UPDATE mark SET saved_at_ms = saved_at_ms / 1000, liked_at_ms = liked_at_ms / 1000",
            )
            val before = phone.whatTheUserHas()
            phone.run { restore(backup) }
            val after = phone.whatTheUserHas()
            for ((name, rows) in before) assertTrue(
                after.getValue(name).containsAll(rows),
                "$name: ${rows - after.getValue(name).toSet()}",
            )
            val brought = other.whatTheUserHas()
            for (name in listOf("plays", "lists", "entries", "progress")) assertTrue(
                after.getValue(name).containsAll(brought.getValue(name)),
                name,
            )
        } finally {
            other.close()
        }
    }
}
