package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Tags
import org.vehicoule.engine.library.Scan
import org.vehicoule.engine.library.await
import org.vehicoule.engine.makeList
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent

/** Rule 14: a file that is surely the restored song takes back all that was done with it. */
class LocalFilesTest {
    private val phone = Phone()
    private val song = online("t1", "Lumière", isrc = "ZZNOR2600001")
    private val sure = Tags("LUMIERE", "ana ferreira", durationMs = 202_000)
    private val doubtful = Tags("Lumière", "Ana Ferreira", durationMs = 210_000)

    @AfterTest fun clean() = phone.close()

    /** [items] of an older device: liked, played, half heard, and in a list. */
    private suspend fun backupOf(vararg items: Item): ByteArray {
        val old = Phone()
        try {
            lateinit var backup: ByteArray
            old.run {
                for (item in items) library.like(item, true)
                library.makeList(Universe.MUSIC, "Evenings", items.toList())
            }
            items.forEachIndexed { i, item ->
                old.play(item.id, 1_000L + i)
                old.progress(item.id, 50_000, 25, at = 5)
            }
            old.run { backup = settings.backup() }
            return backup
        } finally {
            old.close()
        }
    }

    private suspend fun LocalEngine.restore(backup: ByteArray) =
        assertEquals(Answer.Ok(Unit), settings.restore(backup))

    private suspend fun LocalEngine.scan(vararg files: Tags): List<Item> {
        val start = phone.folders.tagCalls.get()
        files.forEachIndexed { i, tags ->
            phone.folders.put("/m", "${start + i}.mp3", tags, bytes = 1_000L + start + i)
        }
        library.addFolder("/m", "Music")
        return tracks()
    }

    /** One item is left, it is the file, and it has everything. */
    private suspend fun LocalEngine.assertTookBack(file: Item) {
        assertEquals(listOf(file.id.value), phone.rows("SELECT item_id FROM file"))
        assertEquals(listOf(file.id), tracks(Shelf.LIKED).map { it.id })
        assertEquals(listOf(file.id), library.history(Universe.MUSIC).first().map { it.item.id })
        val list = library.lists(Universe.MUSIC).first().single()
        assertEquals(listOf(file.id), library.entries(list.id).first().map { it.item.id })
        library.marks.await { it.liked == setOf(file.id) && it.progress == mapOf(file.id to 0.25f) }
        assertEquals(listOf("1"), phone.rows("SELECT count(*) FROM item WHERE kind = 'track'"))
        // It waits for no other file.
        assertEquals(emptyList(), phone.rows("SELECT item_id FROM restored"))
    }

    @Test
    fun `a restore between scan batches cannot join the first of two identical files`() =
        runBlocking {
            val backup = backupOf(song)
            val db = Database(phone.library.path)
            try {
                db.use { folderQueries.putFolder("/m", "Music") }
                repeat(65) {
                    phone.folders.put("/m", "$it.mp3", if (it % 64 == 0) sure else doubtful)
                }
                val paused = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                phone.folders.onTags = { _, call ->
                    if (call == 65) {
                        paused.complete(Unit)
                        resume.await()
                    }
                }
                val scan = async {
                    Scan(db, phone.folders, System::currentTimeMillis, emptyMap(), emptyMap()).run(
                        setOf("/m"),
                    ) {}
                }
                paused.await()
                val store = BackupStore(db, phone.backups, System::currentTimeMillis)
                val restore = async(start = CoroutineStart.UNDISPATCHED) { store.restore(backup) }
                try {
                    assertEquals(0, phone.backups.steps)
                } finally {
                    resume.complete(Unit)
                }
                scan.await()
                assertEquals(Answer.Ok(Unit), restore.await())
                assertEquals(emptyList(), phone.rows("SELECT id FROM merged"))
            } finally {
                db.close()
            }
        }

    @Test
    fun `at once for a file that was already scanned`() = runBlocking {
        val backup = backupOf(song)
        phone.run {
            val file = scan(sure).single()
            restore(backup)
            assertTookBack(file)
            assertEquals("LUMIERE", tracks().single().title)
        }
    }

    @Test
    fun `later for a file scanned after it, even after a restart`() = runBlocking {
        val backup = backupOf(song)
        phone.run {
            restore(backup)
            assertEquals(listOf(song.id), tracks(Shelf.LIKED).map { it.id })
        }
        phone.run { assertTookBack(scan(sure).single()) }
    }

    @Test
    fun `a file in a later scan too, among others`() = runBlocking {
        val backup = backupOf(song)
        phone.run {
            restore(backup)
            val other = scan(Tags("Harbour Lights", "Ana Ferreira", durationMs = 188_000))
            assertEquals(1, other.count { it.id != song.id })
            assertEquals(listOf(song.id), tracks(Shelf.LIKED).map { it.id })
            val file = scan(sure).single { it.title == "LUMIERE" }
            assertEquals(listOf(file.id), tracks(Shelf.LIKED).map { it.id })
            assertNotEquals(song.id, file.id)
        }
    }

    @Test
    fun `a code is enough, however it is written`() = runBlocking {
        val backup = backupOf(song)
        val coded =
            Tags("Said another way", "Somebody", durationMs = 205_000, isrc = "zznor2600001")
        phone.run {
            val file = scan(coded).single()
            restore(backup)
            assertTookBack(file)
        }
    }

    @Test
    fun `a code is enough for a file scanned after it`() = runBlocking {
        val backup = backupOf(song)
        val coded =
            Tags("Said another way", "Somebody", durationMs = 205_000, isrc = "zznor2600001")
        phone.run {
            restore(backup)
            assertTookBack(scan(coded).single())
        }
    }

    @Test
    fun `a doubtful file takes nothing, before or after, until a sure one comes`() = runBlocking {
        val backup = backupOf(song)
        phone.run {
            scan(doubtful)
            restore(backup)
            // Another doubtful one, this time after.
            scan(doubtful.copy(durationMs = null))
            assertEquals(listOf(song.id), tracks(Shelf.LIKED).map { it.id })
            assertEquals(
                listOf(song.id),
                library.history(Universe.MUSIC).first().map { it.item.id },
            )
            assertEquals(listOf("3"), phone.rows("SELECT count(*) FROM item WHERE kind = 'track'"))
            assertEquals(listOf(song.id.value), phone.rows("SELECT item_id FROM restored"))

            val file = scan(sure).single { it.title == "LUMIERE" }
            assertEquals(listOf(file.id), tracks(Shelf.LIKED).map { it.id })
        }
    }

    @Test
    fun `two files that are both surely the song take nothing`() = runBlocking {
        val backup = backupOf(song)
        phone.run {
            val files = scan(sure, sure.copy(durationMs = 201_000)).map { it.id }
            assertEquals(2, files.size)
            restore(backup)
            assertEquals(listOf(song.id), tracks(Shelf.LIKED).map { it.id })
            assertEquals(
                files.toSet(),
                phone.rows("SELECT item_id FROM file").map(::ItemId).toSet(),
            )
        }
    }

    @Test
    fun `two restored songs that are both surely one file join neither`() = runBlocking {
        val north = online("t1", "Lumière")
        val south = online("77", "Lumiere", 202_000, plugin = "south")
        val backup = backupOf(north, south)
        val fileTags = Tags("Lumière", "Ana Ferreira", durationMs = 201_000)
        // File scanned first, then restore.
        phone.run {
            val file = scan(fileTags).single()
            restore(backup)
            assertEquals(emptyList(), phone.rows("SELECT id FROM merged"))
            assertEquals(
                setOf(north.id.value, south.id.value),
                phone.rows("SELECT item_id FROM restored").toSet(),
            )
            assertEquals(setOf(north.id, south.id), tracks(Shelf.LIKED).map { it.id }.toSet())
            assertEquals(listOf(file.id.value), phone.rows("SELECT item_id FROM file"))
        }
        // Restore first, then file scanned.
        val second = Phone()
        try {
            second.run { restore(backup) }
            second.folders.put("/m", "1.mp3", fileTags, bytes = 1_000L)
            second.run {
                library.addFolder("/m", "Music")
                assertEquals(emptyList(), second.rows("SELECT id FROM merged"))
                assertEquals(
                    setOf(north.id.value, south.id.value),
                    second.rows("SELECT item_id FROM restored").toSet(),
                )
                assertEquals(setOf(north.id, south.id), tracks(Shelf.LIKED).map { it.id }.toSet())
            }
        } finally {
            second.close()
        }
    }

    /** Paused, so that nothing is asked of the network. */
    private fun Phone.download(id: ItemId) {
        sql("INSERT INTO download VALUES (?, 'paused', NULL, 1)", id.value)
        sql("INSERT INTO download_reason(item_id, owner_id) VALUES (?, ?)", id.value, id.value)
    }

    @Test
    fun `a restored song with a download keeps its ID and gets the file`() = runBlocking {
        val backup = backupOf(song)
        phone.run { restore(backup) }
        phone.download(song.id)
        phone.run { assertTookBack(scan(sure).single { it.id == song.id }) }
        assertEquals(listOf(song.id.value), phone.rows("SELECT item_id FROM download"))
    }

    @Test
    fun `a restored song with a download goes into the album and artist of its file`() =
        runBlocking {
            val backup = backupOf(song)
            phone.run { restore(backup) }
            phone.download(song.id)
            phone.run {
                val _ = scan(sure.copy(album = "Quay", durationMs = 203_000))
            }
            val length = "SELECT duration_ms FROM item WHERE id = '${song.id.value}'"
            assertEquals(listOf("203000"), phone.rows(length))
            assertEquals(listOf("1|1"), phone.rows(Links.format(song.id.value)))
            val found = "SELECT i.id FROM item_search s JOIN item i ON i.pk = s.rowid"
            assertEquals(
                listOf(song.id.value),
                phone.rows("$found WHERE item_search MATCH 'quay' AND i.kind = 'track'"),
            )
        }

    @Test
    fun `a restored song with a download keeps its artist when its file names none`() =
        runBlocking {
            val backup = backupOf(song)
            phone.run { restore(backup) }
            phone.download(song.id)
            phone.run {
                val _ = scan(Tags("Lumière", isrc = "ZZNOR2600001", durationMs = 202_000))
            }
            assertEquals(listOf(song.id.value), phone.rows("SELECT item_id FROM file"))
            assertEquals(
                song.creators.map { it.name },
                phone.rows("SELECT name FROM creator WHERE item_id = '${song.id.value}'"),
            )
        }

    @Test
    fun `at once too when the song here already has a download`() = runBlocking {
        val backup = backupOf(song)
        phone.run { library.save(listOf(song), true) }
        // Written in two steps: a running engine would remove a download nobody asked for yet.
        phone.download(song.id)
        phone.run {
            scan(sure)
            restore(backup)
            assertTookBack(tracks().single())
            assertEquals(song.id, tracks().single().id)
        }
    }

    @Test
    fun `joining is the same whether the files or the backup came first`() = runBlocking {
        val backup =
            backupOf(song, online("t2", "帰り道", 176_000, "藤井 春"), online("t3", "Only online"))
        val files = arrayOf(sure, Tags("帰り道", "藤井 春", durationMs = 175_000))
        fun Phone.titles() =
            mapOf(
                    "liked" to
                        rows(
                            "SELECT title FROM mark JOIN item ON id = item_id WHERE liked_at_ms > 0",
                        ),
                    "played" to
                        rows(
                            "SELECT started_at_ms || title FROM play JOIN item ON item.id = item_id",
                        ),
                    "listed" to
                        rows(
                            "SELECT e.position || title FROM user_list_entry e JOIN item ON item.id = item_id",
                        ),
                    "waiting" to rows("SELECT title FROM restored JOIN item ON id = item_id"),
                )
                .mapValues { it.value.sorted() }
        phone.run {
            scan(*files)
            restore(backup)
        }
        val first = phone.titles()
        assertEquals(listOf("LUMIERE", "Only online", "帰り道"), first["liked"])
        assertEquals(listOf("Only online"), first["waiting"])

        val second = Phone()
        try {
            second.run { restore(backup) }
            files.forEachIndexed { i, tags ->
                second.folders.put("/m", "$i.mp3", tags, bytes = 1L + i)
            }
            second.run { library.addFolder("/m", "Music") }
            assertSameContent(first, second.titles())
        } finally {
            second.close()
        }
    }
}

private const val Links =
    "SELECT (SELECT count(*) FROM item a WHERE a.id = i.parent_id AND a.kind = 'album') || '|' || " +
        "(SELECT count(*) FROM creator c JOIN item p ON p.id = c.person_id WHERE c.item_id = i.id) " +
        "FROM item i WHERE i.id = '%s'"
