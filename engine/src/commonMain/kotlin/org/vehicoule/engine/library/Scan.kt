package org.vehicoule.engine.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Tags
import org.vehicoule.engine.keep
import org.vehicoule.engine.newItemId
import org.vehicoule.engine.rewrite

private const val BatchSize = 64
private const val MaxTagReaders = 4

/** Serializes folder scans, coalesces waiting requests, and cancels a folder's scan on removal. */
internal class ScanCoordinator(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val lock = Mutex()
    private val _scanning = MutableStateFlow<String?>(null)
    val scanning: StateFlow<String?> = _scanning.asStateFlow()

    private var workerRunning = false
    private var activeFolder: String? = null
    private var activeJob: Job? = null
    private val removing = HashSet<String>()

    private var pendingAll = false
    private val pendingFolders = LinkedHashSet<String>()
    private val waitingAll = ArrayList<CompletableDeferred<Unit>>()
    private val waitingFolders = HashMap<String, MutableList<CompletableDeferred<Unit>>>()

    suspend fun addFolder(location: String, name: String) {
        database.use { folderQueries.putFolder(location, name) }
        enqueue(location).await()
    }

    suspend fun scanAll() {
        enqueue(null).await()
    }

    suspend fun removeFolder(location: String) {
        val jobToJoin: Job?
        val cancelledWaiters: List<CompletableDeferred<Unit>>
        lock.withLock {
            removing += location
            pendingFolders.remove(location)
            cancelledWaiters = waitingFolders.remove(location).orEmpty()
            jobToJoin = if (activeFolder == location) activeJob else null
            jobToJoin?.cancel()
        }
        for (waiter in cancelledWaiters) waiter.complete(Unit)
        try {
            jobToJoin?.join()
            database.use { removeFolderAndCleanup(location) }
        } finally {
            withContext(NonCancellable) { lock.withLock { removing.remove(location) } }
        }
    }

    private suspend fun enqueue(folder: String?): CompletableDeferred<Unit> {
        val done = CompletableDeferred<Unit>()
        lock.withLock {
            if (folder == null) {
                pendingAll = true
                waitingAll += done
            } else {
                pendingFolders += folder
                waitingFolders.getOrPut(folder) { ArrayList() }.add(done)
            }
            if (!workerRunning) {
                workerRunning = true
                scope.launch { runLoop() }
            }
        }
        return done
    }

    private suspend fun runLoop() {
        var idle = false
        val batchAllWaiters = ArrayList<CompletableDeferred<Unit>>()
        val batchFolderWaiters = HashMap<String, List<CompletableDeferred<Unit>>>()
        try {
            while (true) {
                batchAllWaiters.clear()
                batchFolderWaiters.clear()
                val doAll: Boolean
                val specific: List<String>
                lock.withLock {
                    if (!pendingAll && pendingFolders.isEmpty()) {
                        workerRunning = false
                        idle = true
                        return
                    }
                    doAll = pendingAll
                    pendingAll = false
                    specific = pendingFolders.toList()
                    pendingFolders.clear()
                    batchAllWaiters += waitingAll
                    waitingAll.clear()
                    batchFolderWaiters += waitingFolders
                    waitingFolders.clear()
                }
                val targets =
                    if (doAll) database.use { folderQueries.folderLocations().executeAsList() }
                    else specific
                val scanned = HashSet<String>()
                for (folder in targets) {
                    if (!scanned.add(folder)) continue
                    scanOne(folder)
                    for (w in batchFolderWaiters.remove(folder).orEmpty()) w.complete(Unit)
                }
                for (waiters in batchFolderWaiters.values) {
                    for (w in waiters) w.complete(Unit)
                }
                for (w in batchAllWaiters) w.complete(Unit)
            }
        } finally {
            // Stopped in the middle: nobody may wait forever. When idle, whoever asks from now on
            // has
            // another worker, and must not be touched.
            if (!idle)
                withContext(NonCancellable) {
                    _scanning.value = null
                    val leftover = ArrayList<CompletableDeferred<Unit>>()
                    leftover += batchAllWaiters
                    for (list in batchFolderWaiters.values) leftover += list
                    lock.withLock {
                        activeFolder = null
                        activeJob = null
                        workerRunning = false
                        leftover += waitingAll
                        waitingAll.clear()
                        for (list in waitingFolders.values) leftover += list
                        waitingFolders.clear()
                        pendingAll = false
                        pendingFolders.clear()
                    }
                    for (w in leftover) w.complete(Unit)
                }
        }
    }

    private suspend fun scanOne(folder: String) {
        val job: Job = lock.withLock {
            if (folder in removing) return
            _scanning.value = folder
            activeFolder = folder
            scope
                .launch {
                    val scan = FolderScan(database, device, folder, now)
                    try {
                        scan.run()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A full disk, for example. Even that may be impossible to write down.
                        try {
                            scan.setProblem("failed")
                        } catch (_: Exception) {}
                    }
                }
                .also { activeJob = it }
        }
        try {
            job.join()
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (activeJob == job) {
                        activeFolder = null
                        activeJob = null
                    }
                    if (_scanning.value == folder) _scanning.value = null
                }
            }
        }
    }
}

private class FolderScan(
    private val database: Database,
    private val device: Folders,
    private val folder: String,
    private val now: () -> Long,
) {
    private val folderItems = HashMap<String, FolderItemRef>()

    suspend fun run() {
        val listing =
            try {
                device.list(folder)
            } catch (e: CancellationException) {
                throw e
            } catch (_: FolderLost) {
                setProblem("access_lost")
                return
            } catch (_: Exception) {
                setProblem("failed")
                return
            }

        var hadProblem = false
        val known: Map<String, KnownFile> = database.use {
            if (!folderQueries.folderExists(folder).executeAsOne()) return@use emptyMap()
            hadProblem = folderQueries.folderProblem(folder).executeAsOneOrNull()?.problem != null
            folderQueries.filesInFolder(folder, ::toKnownFile).executeAsList().associateBy {
                it.location
            }
        }

        val foundByLocation = listing.files.associateBy { it.location }
        val (same, rawChanged) =
            listing.files.partition { file ->
                known[file.location]?.let {
                    it.bytes == file.bytes && it.modifiedAtMs == file.modifiedAtMs
                } ?: false
            }
        val gone =
            if (listing.complete) known.values.filter { it.location !in foundByLocation }
            else emptyList()
        val returning = same.filter { known.getValue(it.location).missing }
        val newlyGone = gone.filter { !it.missing }

        // Fast path: nothing changed, no missing transitions, no problem to clear.
        if (rawChanged.isEmpty() && returning.isEmpty() && newlyGone.isEmpty() && !hadProblem) {
            return
        }

        if (rawChanged.isNotEmpty()) {
            val movable = HashMap<Long, MutableList<KnownFile>>()
            for (k in gone) movable.getOrPut(k.bytes) { ArrayList() }.add(k)
            for (k in known.values) {
                if (k.missing && k.location !in foundByLocation && k !in gone) {
                    movable.getOrPut(k.bytes) { ArrayList() }.add(k)
                }
            }
            database.use {
                for (fi in folderQueries.folderItems().executeAsList()) {
                    folderItems[fi.key] =
                        FolderItemRef(fi.item_id, fi.cover?.let { Cover(it, fi.cover_small) })
                }
                for (other in
                    folderQueries.missingFilesOtherFolders(folder, ::toKnownFile).executeAsList()) {
                    movable.getOrPut(other.bytes) { ArrayList() }.add(other)
                }
            }

            // Process known paths before brand-new ones so displaced songs enter `movable` first.
            val (atKnown, brandNew) = rawChanged.partition { it.location in known }
            val semaphore = Semaphore(MaxTagReaders)

            for (batch in (atKnown + brandNew).chunked(BatchSize)) {
                val read = coroutineScope {
                    batch
                        .map { file ->
                            async { semaphore.withPermit { file to safeTags(file) } }
                        }
                        .awaitAll()
                }
                val coversNeeded = storeBatch(read, known, movable)
                fetchCovers(coversNeeded)
            }
        }

        if (hadProblem || returning.isNotEmpty() || newlyGone.isNotEmpty()) {
            database.use {
                if (hadProblem && folderQueries.folderExists(folder).executeAsOne()) {
                    folderQueries.setFolderProblem(null, folder)
                }
                val affectedAlbums = LinkedHashSet<String>()
                for (file in returning) {
                    val k = known.getValue(file.location)
                    folderQueries.setFileMissing(0L, file.location, k.itemId)
                    k.parentId?.let { affectedAlbums += it }
                }
                for (file in newlyGone) {
                    // Does nothing if the file moved: its old row was already deleted.
                    folderQueries.setFileMissing(1L, file.location, file.itemId)
                    file.parentId?.let { affectedAlbums += it }
                }
                for (albumId in affectedAlbums) recomputeAlbum(albumId)
            }
        }
    }

    suspend fun setProblem(problem: String) {
        database.use {
            if (folderQueries.folderExists(folder).executeAsOne()) {
                folderQueries.setFolderProblem(problem, folder)
            }
        }
    }

    private class CoversNeeded(
        val albums: LinkedHashMap<String, MutableList<FoundFile>>,
        val tracks: LinkedHashMap<String, FoundFile>,
    )

    private suspend fun storeBatch(
        read: List<Pair<FoundFile, Tags>>,
        known: Map<String, KnownFile>,
        movable: MutableMap<Long, MutableList<KnownFile>>,
    ): CoversNeeded = database.use {
        val needAlbums = LinkedHashMap<String, MutableList<FoundFile>>()
        val needTracks = LinkedHashMap<String, FoundFile>()
        val affectedAlbums = LinkedHashSet<String>()
        val displaced = HashSet<String>()
        val t = now()

        // Register all displaced songs in this batch first so even a path swap preserves IDs.
        for ((file, tags) in read) {
            val existing = known[file.location] ?: continue
            val fallbackTitle = file.name.substringBeforeLast('.').ifEmpty { file.name }
            if (!existing.isSameSong(tags, fallbackTitle)) {
                movable.getOrPut(existing.bytes) { ArrayList() }.add(existing)
                displaced += file.location
            }
        }

        for ((file, tags) in read) {
            val fallbackTitle = file.name.substringBeforeLast('.').ifEmpty { file.name }
            val existing = known[file.location]
            val here = if (existing != null && file.location !in displaced) existing else null
            val moved =
                if (here != null) null
                else movable[file.bytes]?.firstOrNull { it.isSameSong(tags, fallbackTitle) }
            if (moved != null) {
                movable[file.bytes]?.remove(moved)
                folderQueries.deleteFileIfItem(moved.location, moved.itemId)
            }

            val matched = here ?: moved
            val title = tags.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle
            val creators = resolveCreators(folderItems, splitArtists(tags.artist))
            val albumTitle = tags.album?.trim()?.takeIf { it.isNotEmpty() }
            val albumArtist = tags.albumArtist?.trim()?.takeIf { it.isNotEmpty() }
            val albumRef =
                if (albumTitle != null) {
                    resolveAlbum(folderItems, albumTitle, albumArtist, file.parent, tags.year, t)
                        .also { affectedAlbums += it.id }
                } else {
                    null
                }
            if (matched?.parentId != null && matched.parentId != albumRef?.id) {
                affectedAlbums += matched.parentId
            }

            val cover = if (albumRef != null) albumRef.cover else matched?.cover
            val itemId = matched?.itemId?.let(::ItemId) ?: newItemId()
            val item =
                Item(
                    id = itemId,
                    universe = Universe.MUSIC,
                    kind = Kind.TRACK,
                    title = title,
                    creators = creators,
                    durationMs = tags.durationMs,
                    year = tags.year,
                    cover = cover,
                    codes = Codes(isrc = tags.isrc?.trim()?.takeIf { it.isNotEmpty() }),
                    parent =
                        if (albumTitle != null && albumRef != null) {
                            Parent(albumTitle, ItemId(albumRef.id))
                        } else {
                            null
                        },
                    number = tags.number,
                    group = tags.disc,
                )
            if (matched != null) {
                rewrite(itemId, item)
            } else {
                keep(item)
                libraryQueries.markSaved(itemId.value, t)
            }
            folderQueries.putFile(
                file.location,
                folder,
                itemId.value,
                file.bytes,
                file.modifiedAtMs,
            )

            if (albumRef != null) {
                if (albumRef.cover == null) {
                    needAlbums.getOrPut(albumRef.id) { ArrayList() }.add(file)
                }
            } else if (cover == null) {
                needTracks[itemId.value] = file
            }
        }

        for (albumId in affectedAlbums) recomputeAlbum(albumId)
        CoversNeeded(needAlbums, needTracks)
    }

    private suspend fun fetchCovers(needed: CoversNeeded) {
        if (needed.albums.isEmpty() && needed.tracks.isEmpty()) return
        val albumCovers = LinkedHashMap<String, Cover>()
        for ((albumId, files) in needed.albums) {
            val ref = folderItems.values.firstOrNull { it.id == albumId }
            if (ref?.cover != null) continue
            for (file in files) {
                val cover = safeCover(file)
                if (cover != null) {
                    albumCovers[albumId] = cover
                    ref?.cover = cover
                    break
                }
            }
        }
        val trackCovers = LinkedHashMap<String, Cover>()
        for ((trackId, file) in needed.tracks) {
            val cover = safeCover(file)
            if (cover != null) trackCovers[trackId] = cover
        }
        if (albumCovers.isEmpty() && trackCovers.isEmpty()) return
        database.use {
            for ((albumId, cover) in albumCovers) {
                folderQueries.setAlbumAndTracksCover(cover.large, cover.small, albumId)
            }
            for ((trackId, cover) in trackCovers) {
                folderQueries.setItemCover(cover.large, cover.small, trackId)
            }
        }
    }

    private suspend fun safeTags(file: FoundFile): Tags =
        try {
            device.tags(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Tags()
        }

    private suspend fun safeCover(file: FoundFile): Cover? =
        try {
            device.cover(file)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}
