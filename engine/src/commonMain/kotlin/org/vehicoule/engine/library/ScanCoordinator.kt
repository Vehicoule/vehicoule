package org.vehicoule.engine.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.engine.Database
import org.vehicoule.engine.Folders
import org.vehicoule.engine.isDiskFull

/**
 * One worker takes the requests waiting at the start of each pass. A pass looks at every folder,
 * even for one more: only then does a song that moved into it keep its item.
 */
internal class ScanCoordinator(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val lock = Mutex()
    private val active = MutableStateFlow<Scanning?>(null)
    val scanning = active.asStateFlow()

    private val additions = linkedMapOf<String, String>()
    private var except = emptySet<String>()
    private val waiting = mutableSetOf<String>()
    private var current: CompletableDeferred<Unit>? = null
    private val removed = mutableSetOf<String>()
    private var pending: CompletableDeferred<Unit>? = null
    private var running: Job? = null

    suspend fun addFolder(location: String, name: String) = enqueue(location, name)

    suspend fun scanAll() = enqueue(null, "")

    suspend fun removeFolder(location: String) {
        lock.withLock {
            additions.remove(location)
            if (running?.isActive == true) {
                removed += location
                running?.cancelAndJoin()
            }
            database.use { removeFolders(listOf(location)) }
        }
    }

    private suspend fun enqueue(location: String?, name: String) {
        lock
            .withLock {
                if (location != null && waiting.any { device.contains(it, location) }) {
                    if (location in waiting)
                        database.use {
                            if (folderQueries.folderExists(location).executeAsOne())
                                folderQueries.putFolder(location, name)
                        }
                    return@withLock checkNotNull(current)
                }
                if (location != null) additions[location] = name
                // Those that the current pass will still look at.
                except = waiting.toSet()
                pending
                    ?: CompletableDeferred<Unit>().also {
                        pending = it
                        if (running == null) scope.launch { runLoop() }
                    }
            }
            .await()
    }

    private suspend fun runLoop() {
        var requested = emptyMap<String, String>()
        var skipped = emptySet<String>()
        var full: Exception? = null
        try {
            while (true) {
                val job = lock.withLock {
                    waiting.clear()
                    if (removed.isEmpty()) {
                        full?.let { current?.completeExceptionally(it) } ?: current?.complete(Unit)
                        full = null
                        current = pending
                        if (current == null) {
                            running = null
                            return
                        }
                        pending = null
                        requested = additions.toMap()
                        skipped = except
                        additions.clear()
                        except = emptySet()
                    } else {
                        // Removal interrupted a pass. Finish the other folders for its callers.
                        requested = requested - removed
                        removed.clear()
                    }
                    scope
                        .launch {
                            try {
                                scan(requested, skipped)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // Other failures are in the state of the folders.
                                if (e.isDiskFull()) full = e
                            } finally {
                                active.value = null
                            }
                        }
                        .also { running = it }
                }
                job.join()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                lock.withLock {
                    current?.cancel()
                    pending?.cancel()
                    pending = null
                    running = null
                }
            }
            throw e
        }
    }

    private suspend fun scan(requested: Map<String, String>, skipped: Set<String>) {
        val targets = linkedSetOf<String>()
        val replacements = linkedMapOf<String, List<String>>()
        database.use {
            val roots = folderQueries.folderLocations().executeAsList().toMutableList()
            for ((location, name) in requested) {
                val outer = roots.firstOrNull { it != location && device.contains(it, location) }
                if (outer != null) {
                    targets += outer
                    continue
                }
                val children = roots.filter { it != location && device.contains(location, it) }
                if (children.isEmpty()) folderQueries.putFolder(location, name)
                else {
                    targets.removeAll(children)
                    roots.removeAll(children)
                    replacements[location] = children.flatMap {
                        replacements.remove(it) ?: listOf(it)
                    }
                }
                if (location !in roots) roots += location
                targets += location
            }
            targets += roots - skipped
        }
        if (targets.isEmpty()) return
        val pass = Scan(database, device, now, requested, replacements)
        try {
            lock.withLock { waiting += targets }
            pass.run(targets) { scanning ->
                lock.withLock { waiting -= scanning.folder }
                active.value = scanning
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            database.use {
                for (folder in targets) {
                    if (
                        folderQueries.folderProblem(folder).executeAsOneOrNull()?.problem !=
                            "access_lost"
                    ) {
                        failFolder("failed", folder)
                    }
                }
            }
            if (e.isDiskFull()) throw e
        }
    }
}
