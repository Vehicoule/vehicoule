package org.vehicoule.engine.library

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Cover
import org.vehicoule.api.ItemId
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Listing
import org.vehicoule.engine.Tags
import org.vehicoule.engine.items
import org.vehicoule.engine.seeds

/**
 * Files move, swap, leave and come back; folders are added, removed, unplugged; scans are cut. At
 * the end, with everything back in order, each song must still be the item that was liked.
 */
class FoldersRandomTest {
    private class Song(val number: Int, val bytes: Long) {
        val tags = Tags("Song $number", "Ana", durationMs = 60_000L + number * 5_000L)
    }

    /** With [byRoot], an address depends on the folder it was found through, as on Android. */
    private class Disk(private val byRoot: Boolean) : Folders {
        val songs = sortedMapOf<String, Song>()
        val lost = mutableSetOf<String>()
        val partial = mutableSetOf<String>()

        /** The scan is cancelled when it reads this song. */
        var cutAt: Int? = null
        private val shown = HashMap<String, Song>()

        override fun contains(outer: String, inner: String) =
            inner == outer || inner.startsWith("$outer/")

        override suspend fun list(folder: String): Listing {
            if (folder in lost) throw FolderLost()
            val files =
                songs
                    .filterKeys { it.startsWith("$folder/") }
                    .map { (path, song) ->
                        val location = if (byRoot) "$folder!$path" else path
                        shown[location] = song
                        // Another song at the same place never has the same date.
                        val date = song.number.toLong()
                        FoundFile(location, path, path.substringBeforeLast('/'), song.bytes, date)
                    }
            return if (folder in partial) Listing(files.drop(1), complete = false)
            else Listing(files, complete = true)
        }

        override suspend fun tags(file: FoundFile): Tags {
            val song = shown.getValue(file.location)
            if (song.number == cutAt) throw CancellationException("cut")
            return song.tags
        }

        override suspend fun cover(file: FoundFile): Cover? = null
    }

    private class World(seed: Int) : AutoCloseable {
        private val random = Random(seed)
        private val env = LibraryFixture()
        private val disk = Disk(byRoot = seed % 2 == 0)
        private val library = LocalLibrary(env.database, disk, env.scope) { env.clock }
        private val roots = listOf("/a", "/a/x", "/b", "/c")
        private val liked = HashMap<Int, String>()
        private val log = ArrayList<String>()
        private var made = 0

        /** Some scans write in several batches. */
        private val start = if (seed % 5 == 0) 130 else 5

        private fun newPath() = "${roots.random(random)}/${made++}"

        private fun create() {
            val path = newPath()
            disk.songs[path] = Song(made, bytes = 1_000L * random.nextInt(1, 4))
            log += "new $path"
        }

        private suspend fun likeAll() {
            for ((number, id) in present()) {
                if (number in liked) continue
                liked[number] = id
                library.like(env.database.use { items(listOf(ItemId(id))).single() }, true)
            }
        }

        /** Song number to item, for the files that can be opened. */
        private suspend fun present(): List<Pair<Int, String>> =
            env.query(
                "SELECT i.title, i.id FROM file f JOIN folder fo ON fo.location = f.folder JOIN item i ON i.id = f.item_id WHERE f.missing = 0 AND fo.problem IS NULL",
            ) {
                it.getString(0)!!.removePrefix("Song ").toInt() to it.getString(1)!!
            }

        private suspend fun calm() {
            disk.lost.clear()
            disk.partial.clear()
            library.scan()
        }

        private suspend fun step() {
            val troubled = disk.lost.isNotEmpty() || disk.partial.isNotEmpty()
            val path = disk.songs.keys.randomOrNull(random)
            when (random.nextInt(12)) {
                0 -> create()
                1,
                2 ->
                    // Nobody can tell a move from a copy while a folder cannot be read.
                    if (path != null && !troubled) {
                        val to = newPath()
                        disk.songs[to] = disk.songs.remove(path)!!
                        log += "move $path $to"
                    }
                3,
                4 ->
                    if (path != null && !troubled) {
                        val other = disk.songs.keys.random(random)
                        val song = disk.songs.getValue(path)
                        disk.songs[path] = disk.songs.getValue(other)
                        disk.songs[other] = song
                        log += "swap $path $other"
                    }
                5,
                6 ->
                    roots.random(random).let {
                        log += "add $it"
                        library.addFolder(it, it)
                    }
                7 ->
                    roots.random(random).let {
                        log += "remove $it"
                        library.removeFolder(it)
                    }
                8 -> {
                    calm()
                    val root = roots.random(random)
                    val how = if (random.nextBoolean()) disk.lost else disk.partial
                    log += "trouble $root ${how === disk.lost}"
                    how += root
                }
                9 -> {
                    log += "calm"
                    calm()
                }
                10 -> {
                    disk.cutAt = disk.songs.values.randomOrNull(random)?.number
                    log += "scan cut at ${disk.cutAt}"
                    library.scan()
                    disk.cutAt = null
                }
                else -> {
                    val at = random.nextInt(6)
                    log += "scan with a failed write $at"
                    env.exec(
                        "CREATE TRIGGER full BEFORE INSERT ON file WHEN (SELECT count(*) FROM file) % 6 = $at BEGIN SELECT RAISE(ABORT, 'full'); END",
                    )
                    library.scan()
                    env.exec("DROP TRIGGER full")
                }
            }
            likeAll()
        }

        suspend fun run() {
            repeat(start) { create() }
            library.addFolder("/a", "/a")
            likeAll()
            repeat(14) { step() }
            calm()
            for (root in listOf("/a", "/b", "/c")) library.addFolder(root, root)
            log += "end"
            val found = present()
            val numbers = disk.songs.values.map { it.number }.sorted()
            if (found.map { it.first }.sorted() != numbers) broken("songs $numbers, found $found")
            for ((number, id) in found) {
                val before = liked[number] ?: continue
                if (before != id) broken("song $number was $before, is $id")
            }
            val saved =
                env.query("SELECT item_id FROM mark WHERE saved_at_ms IS NOT NULL") {
                    it.getString(0)!!
                }
            for ((number, id) in found) if (id !in saved) broken("song $number is not saved")
        }

        private fun broken(what: String): Nothing = fail(what + log.joinToString("\n", "\n") { it })

        override fun close() = env.close()
    }

    @Test
    fun `no like is ever lost, whatever happens to the files`() = runBlocking {
        for (seed in seeds(80)) {
            try {
                World(seed.toInt()).use { it.run() }
            } catch (e: AssertionError) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }
}
