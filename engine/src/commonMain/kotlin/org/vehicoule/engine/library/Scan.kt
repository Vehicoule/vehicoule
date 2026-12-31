package org.vehicoule.engine.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.vehicoule.api.Cover
import org.vehicoule.engine.Database
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Listing
import org.vehicoule.engine.Tags
import org.vehicoule.engine.backup.joinRestoredAfterScan

private const val BatchSize = 64

/** The folder being looked at, and how many files it has once that is known. */
internal data class Scanning(val folder: String, val found: Int? = null)

internal class Scan(
    private val database: Database,
    private val device: Folders,
    private val now: () -> Long,
    private val names: Map<String, String>,
    private val replacements: Map<String, List<String>>,
) {
    private val readers = Semaphore(4)
    private val folderItems = mutableMapOf<String, FolderItemRef>()
    private val listings = linkedMapOf<String, Listing>()
    private val owners =
        replacements.flatMap { (root, children) -> children.map { it to root } }.toMap()
    private val albumCovers = mutableSetOf<String>()
    private val deferred = mutableListOf<ScannedSong>()

    suspend fun run(targets: Set<String>, scanning: suspend (Scanning) -> Unit) =
        database.scanOrRestore.withLock { scan(targets, scanning) }

    private suspend fun scan(targets: Set<String>, scanning: suspend (Scanning) -> Unit) {
        for (root in targets) {
            scanning(Scanning(root))
            listRoot(root)
        }
        if (listings.isEmpty()) return
        val known = database.use {
            folderQueries
                .scanFiles(targets + owners.keys, ::toKnownFile)
                .executeAsList()
                .associateBy { it.location }
        }
        recheckMoves(known)
        val found = listings.values.flatMap { it.files }.associateBy { it.location }
        val sizes =
            known.values
                .filterNot { it.unchanged(found[it.location]) }
                .mapTo(hashSetOf()) { it.bytes }
        val changes = listings.mapValues { (_, listing) ->
            listing.files
                .distinctBy { it.location }
                .filterNot { known[it.location]?.unchanged(it) == true }
        }
        if (changes.values.any { it.isNotEmpty() }) {
            database.use {
                for (row in folderQueries.folderItems().executeAsList()) {
                    folderItems[row.key] =
                        FolderItemRef(row.item_id, row.cover?.let { Cover(it, row.cover_small) })
                }
            }
        }
        for ((root, files) in changes) {
            if (files.isEmpty()) continue
            scanning(Scanning(root, listings.getValue(root).files.size))
            // A database error must stop the entire pass. Another folder may hold a move
            // from this one, and retrying needs both halves intact.
            try {
                read(root, files, known, sizes)
            } catch (_: FolderLost) {
                listings.remove(root)
                database.use { failFolder("access_lost", root) }
            }
        }

        val present =
            listings
                .flatMap { (root, listing) -> listing.files.map { it.location to root } }
                .toMap()
        val gone =
            known.values.filter { file ->
                val root = owners[file.folder] ?: file.folder
                // One already missing stays so, even if its folder cannot be read now.
                file.location !in present &&
                    (root == null || file.missing || listings[root]?.complete == true)
            }
        val children = listings.keys.flatMap { replacements[it].orEmpty() }
        val complete = listings.filterValues { it.complete }.keys
        val matches = matchSongs(deferred, known, gone, complete)
        database.use {
            removeFolders(children) {
                val albums = mutableSetOf<String>()
                for (song in deferred) known[song.file.location]?.parentId?.let { albums += it }
                for (root in listings.keys) {
                    if (root in replacements) folderQueries.putFolder(root, names.getValue(root))
                    if (folderQueries.folderProblem(root).executeAsOneOrNull()?.problem != null) {
                        folderQueries.setFolderProblem(null, root)
                        albums += folderQueries.albumsInFolder(root).executeAsList().filterNotNull()
                    }
                }
                for (file in gone) {
                    if (!file.missing && file.folder != null && file.folder !in owners) {
                        folderQueries.setFileMissing(1L, file.location, file.itemId)
                        file.parentId?.let { albums += it }
                    }
                }
                for ((location, root) in present) {
                    val file = known[location] ?: continue
                    if (!file.unchanged(found[location])) continue
                    if (file.missing || file.folder != root) {
                        if (file.folder == null) {
                            libraryQueries.markSaved(file.itemId, now())
                            file.parentId?.let { libraryQueries.markSaved(it, now()) }
                        }
                        folderQueries.putFile(
                            location,
                            root,
                            file.itemId,
                            file.bytes,
                            file.modifiedAtMs,
                        )
                        file.parentId?.let { albums += it }
                    }
                }
                storeSongs(deferred, matches, folderItems, now(), albums)
            }
        }
        joinRestoredAfterScan(database)
    }

    private suspend fun listRoot(root: String) {
        try {
            val listing = device.list(root)
            if (listing.complete || (root !in replacements && root !in listings))
                listings[root] = listing
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listings.remove(root)
            val problem = if (e is FolderLost) "access_lost" else "failed"
            database.use { failFolder(problem, root) }
        }
    }

    // A move after listing the source can look like a copy in a later folder.
    private suspend fun recheckMoves(known: Map<String, KnownFile>) {
        if (listings.size < 2) return
        val newSizes = hashSetOf<Long>()
        for (root in listings.keys.toList().asReversed()) {
            val listing = listings.getValue(root)
            if (!listing.complete) continue
            if (
                newSizes.isNotEmpty() &&
                    listing.files.any {
                        it.bytes in newSizes && known[it.location]?.unchanged(it) == true
                    }
            ) {
                listRoot(root)
            }
            for (file in listing.files) {
                if (file.location !in known) newSizes += file.bytes
            }
        }
    }

    private suspend fun read(
        root: String,
        files: List<FoundFile>,
        known: Map<String, KnownFile>,
        sizes: Set<Long>,
    ) {
        var failedRead = false
        val waiting = mutableListOf<ScannedSong>()
        val covers = mutableSetOf<String>()
        for (batch in files.chunked(BatchSize)) {
            val read = coroutineScope {
                batch
                    .map { file ->
                        async { readers.withPermit { file to readFile { device.tags(file) } } }
                    }
                    .awaitAll()
            }
            val fresh = mutableListOf<ScannedSong>()
            for ((file, tags) in read) {
                val old = known[file.location]
                if (tags == null) failedRead = true
                if (tags == null && old != null) continue
                val song = ScannedSong(root, file, tags ?: Tags())
                val key = song.albumKey
                val immediate = root !in replacements && old == null && file.bytes !in sizes
                if (
                    key == null ||
                        (folderItems[key]?.cover == null && key !in covers && key !in albumCovers)
                ) {
                    val ok = readFile {
                        song.cover = device.cover(file)
                        true
                    }
                    if (ok == null) failedRead = true
                    if (ok == null && old != null) continue
                    if (song.cover != null && key != null) covers += key
                }
                if (immediate) fresh += song else waiting += song
            }
            // Only independent new files can be committed before all identities are known.
            if (fresh.isNotEmpty())
                database.use { storeSongs(fresh, emptyMap(), folderItems, now()) }
        }
        if (failedRead && root in replacements) {
            val current = readFile { device.list(root) }
            if (
                current?.complete != true ||
                    current.files.toSet() != listings.getValue(root).files.toSet()
            )
                throw FolderLost()
        }
        deferred += waiting
        albumCovers += covers
    }

    private suspend fun <T> readFile(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FolderLost) {
            throw e
        } catch (_: Exception) {
            null
        }
}

private fun KnownFile.unchanged(file: FoundFile?) =
    file != null && bytes == file.bytes && modifiedAtMs == file.modifiedAtMs
