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

/** One worker takes the requests waiting at the start of each pass. */
internal class ScanCoordinator(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val lock = Mutex()
    private val active = MutableStateFlow<String?>(null)
    val scanning = active.asStateFlow()

    private val additions = linkedMapOf<String, String>()
    private var scanAllExcept: Set<String>? = null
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
                if (location == null) scanAllExcept = waiting.toSet()
                else if (waiting.any { device.contains(it, location) }) {
                    if (location in waiting)
                        database.use {
                            if (folderQueries.folderExists(location).executeAsOne())
                                folderQueries.putFolder(location, name)
                        }
                    return@withLock checkNotNull(current)
                } else additions[location] = name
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
        var except: Set<String>? = null
        try {
            while (true) {
                val job = lock.withLock {
                    waiting.clear()
                    if (removed.isEmpty()) {
                        current?.complete(Unit)
                        current = pending
                        if (current == null) {
                            running = null
                            return
                        }
                        pending = null
                        requested = additions.toMap()
                        except = scanAllExcept
                        additions.clear()
                        scanAllExcept = null
                    } else {
                        // Removal interrupted a pass. Finish the other folders for its callers.
                        requested = requested - removed
                        removed.clear()
                    }
                    scope
                        .launch {
                            try {
                                scan(requested, except)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Even recording the failure can fail on a full disk.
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

    private suspend fun scan(requested: Map<String, String>, except: Set<String>?) {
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
            if (except != null) targets += roots - except
        }
        if (targets.isEmpty()) return
        val pass = Scan(database, device, now, requested, replacements)
        try {
            lock.withLock { waiting += targets }
            pass.run(targets) { root ->
                lock.withLock { waiting -= root }
                active.value = root
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            database.use {
                for (folder in targets) {
                    if (
                        folderQueries.folderProblem(folder).executeAsOneOrNull()?.problem !=
                            "access_lost"
                    ) {
                        folderQueries.setFolderProblem("failed", folder)
                    }
                }
            }
        }
    }
}
