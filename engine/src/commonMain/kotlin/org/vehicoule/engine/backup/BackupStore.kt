package org.vehicoule.engine.backup

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.codes
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.gzip
import org.vehicoule.engine.isDiskFull
import org.vehicoule.engine.items
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.plugins.parseManifest
import org.vehicoule.engine.sharing.universeCode
import org.vehicoule.engine.sharing.universeFromCode

private const val MAX_SAFETY_COPIES = 3
private const val TEMP_COPY_NAME = "backup-pending.tmp"
private val copyName = Regex("""backup-(\d+)\.json\.gz""")

internal class BackupStore(
    private val database: Database,
    private val files: OwnFiles?,
    private val now: () -> Long,
) {

    suspend fun backup(): ByteArray = gzip(database.use { snapshot(now()) })

    fun readBackup(file: ByteArray): Answer<BackupSummary> {
        val snapshot = parseBackup(file, now()) ?: return Answer.Failed(Problem.UNAVAILABLE)
        return Answer.Ok(snapshot.toSummary())
    }

    suspend fun restore(file: ByteArray): Answer<Unit> =
        database.scanOrRestore.withLock {
            val snapshot = parseBackup(file, now()) ?: return Answer.Failed(Problem.UNAVAILABLE)
            val preparedItems =
                snapshot.items.map { entry ->
                    PreparedItem(
                        entry = entry,
                        sortTitle = fold(entry.item.title),
                        foldedCreators = fold(entry.item.creators.joinToString(" ") { it.name }),
                        foldedParent = fold(entry.item.parent?.title.orEmpty()),
                    )
                }
            val folder = files ?: return Answer.Failed(Problem.UNAVAILABLE)
            val context = coroutineContext
            try {
                writeSafetyCopy(folder)
                database.use {
                    applyRestore(snapshot, preparedItems)
                    // Cancellation while the writer was busy must still roll back the transaction.
                    context.ensureActive()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Answer.Failed(
                    if (e.isDiskFull()) Problem.NO_SPACE else Problem.UNAVAILABLE,
                )
            }
            Answer.Ok(Unit)
        }

    private suspend fun writeSafetyCopy(folder: OwnFiles) {
        val copies =
            folder
                .list()
                .keys
                .mapNotNull { name ->
                    copyName.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()?.let {
                        it to name
                    }
                }
                .sortedBy { it.first }
        // Even when the clock stops or goes back, never replace an earlier copy.
        val date = maxOf(now(), (copies.lastOrNull()?.first ?: -1L) + 1)
        val bytes = backup()
        // Never rotate out a good copy for a snapshot the reader cannot restore.
        check(parseBackup(bytes, now()) != null)
        folder.write(TEMP_COPY_NAME).use {
            it.write(bytes)
            it.sync()
        }
        folder.rename(TEMP_COPY_NAME, "backup-$date.json.gz")
        for ((_, name) in copies.dropLast(MAX_SAFETY_COPIES - 1)) folder.delete(name)
    }
}

private class PreparedItem(
    val entry: BackupItem,
    val sortTitle: String,
    val foldedCreators: String,
    val foldedParent: String,
)

private fun Tables.snapshot(now: Long): BackupSnapshot {
    val ids = backupQueries.touchedIds().executeAsList().toHashSet()
    // Local file locations only exist in file. Only plugin sources are portable.
    val sources =
        backupQueries
            .backupSources()
            .executeAsList()
            .filter { it.item_id in ids && portableSource(it.external_id) }
            .groupBy({ it.item_id }, { BackupSource(it.plugin_id, it.external_id, it.decided_by) })
    val entries =
        backupQueries
            .allListEntries()
            .executeAsList()
            .groupBy({ it.list_id }, { BackupEntry(it.id, it.item_id, it.added_at_ms) })
    return BackupSnapshot(
        format = JsonPrimitive(1),
        madeAtMs = now.coerceAtLeast(0),
        items = items(ids.map(::ItemId)).map { BackupItem(it, sources[it.id.value].orEmpty()) },
        marks = backupQueries.allMarks(::BackupMark).executeAsList(),
        progress = backupQueries.allProgress(::BackupProgress).executeAsList(),
        plays = backupQueries.allPlays(::BackupPlay).executeAsList(),
        lists =
            backupQueries.allLists().executeAsList().map {
                BackupList(
                    it.id,
                    universeCode(Universe.valueOf(it.universe.uppercase())),
                    it.title,
                    it.created_at_ms,
                    it.updated_at_ms,
                    entries[it.id].orEmpty(),
                )
            },
        pins = backupQueries.allPins(::BackupPin).executeAsList(),
        refused =
            backupQueries.allRefused(::BackupRefused).executeAsList().filter { it.itemId in ids },
        merged =
            backupQueries.allMergedRows(::BackupMerged).executeAsList().filter { it.newId in ids },
        plugins =
            backupQueries.backupPlugins().executeAsList().map {
                BackupPluginEntry(
                    it.id,
                    parseManifest(it.manifest)?.name?.takeIf(String::isNotBlank) ?: it.id,
                    it.catalogue?.takeIf(::publicAddress),
                    it.position.toInt().coerceAtLeast(0),
                    it.enabled != 0L,
                )
            },
        catalogues = backupQueries.catalogueUrls().executeAsList().filter(::publicAddress),
    )
}

private fun Tables.applyRestore(snapshot: BackupSnapshot, preparedItems: List<PreparedItem>) {
    val localItems = backupQueries.allItemIds().executeAsList().associateBy { it.id }
    val localFileItems = backupQueries.allFileItemIds().executeAsList().toHashSet()
    val localMerged =
        backupQueries.allMergedRows().executeAsList().associate { it.id to it.item_id }
    val localSources =
        backupQueries
            .backupSources()
            .executeAsList()
            .groupBy({ it.plugin_id to it.external_id }, { it.item_id })
    // Two distinct items may legitimately share a source. Never turn that into an alias.
    val owners =
        snapshot.items.asSequence().flatMap { it.sources }.groupingBy { it.key }.eachCount()
    val localEntries = backupQueries.allEntryIds().executeAsList().associateBy { it.id }
    val localLists = backupQueries.allLists().executeAsList().associateBy { it.id }
    val listMaxPos = HashMap<String, Long>()
    for (row in backupQueries.listMaxPositions().executeAsList()) {
        listMaxPos[row.list_id] = row.max_pos
    }

    fun resolveLocal(id: String): String? = if (id in localItems) id else localMerged[id]

    // The other device may have joined two songs that still have separate entries here.
    val previousOwners =
        snapshot.merged.groupBy({ it.newId }, { resolveLocal(it.oldId) }).mapValues {
            it.value.filterNotNull().toSet()
        }

    fun findExisting(entry: BackupItem): String? {
        val id = entry.item.id.value
        resolveLocal(id)?.let {
            return it
        }
        val aliases = previousOwners[id].orEmpty()
        if (aliases.isNotEmpty()) return aliases.singleOrNull()
        return entry.sources
            .filter { owners[it.key] == 1 }
            .mapNotNull { localSources[it.key]?.singleOrNull() }
            .distinct()
            .singleOrNull()
    }

    val resolvedIds = HashMap<String, String>(preparedItems.size)
    for (prepared in preparedItems) {
        val entry = prepared.entry
        val item = entry.item
        val backupId = item.id.value
        val existingId = findExisting(entry)
        val targetId =
            if (existingId != null) {
                val local = localItems.getValue(existingId)
                require(
                    local.kind == item.kind.name.lowercase() &&
                        local.universe == item.universe.name.lowercase(),
                )
                if (backupId != existingId && backupId !in localItems) {
                    backupQueries.insertMergedIgnore(backupId, existingId)
                }
                existingId
            } else {
                backupQueries.insertRestoredItem(
                    id = backupId,
                    universe = item.universe.name.lowercase(),
                    kind = item.kind.name.lowercase(),
                    section = item.section?.name?.lowercase(),
                    title = item.title,
                    sortTitle = prepared.sortTitle,
                    parentTitle = item.parent?.title,
                    number = item.number?.toLong(),
                    group = item.group?.toLong(),
                    count = item.count?.toLong(),
                    year = item.year?.toLong(),
                    durationMs = item.durationMs,
                    explicit = item.explicit?.let { if (it) 1L else 0L },
                    cover = item.cover?.large,
                    coverSmall = item.cover?.small,
                )
                item.creators.forEachIndexed { index, creator ->
                    creditQueries.addCreator(backupId, index.toLong(), creator.name, null)
                }
                for ((name, value) in codes(item.codes)) {
                    creditQueries.addCode(backupId, name, value)
                }
                itemQueries.indexFolded(prepared.foldedCreators, prepared.foldedParent, backupId)
                backupId
            }
        resolvedIds[backupId] = targetId
        for (source in entry.sources) {
            val here = localSources[source.key]
            if (here != null && targetId !in here && owners[source.key] == 1) continue
            backupQueries.insertSourceIgnore(
                source.pluginId,
                source.externalId,
                targetId,
                source.decidedBy,
            )
        }
        if (targetId !in localFileItems) {
            backupQueries.insertRestoredIgnore(targetId)
        }
    }

    for (mark in snapshot.marks) {
        val targetId = resolvedIds.getValue(mark.itemId)
        backupQueries.mergeMark(targetId, mark.savedAtMs, mark.likedAtMs, mark.finishedAtMs)
    }
    for (p in snapshot.progress) {
        val targetId = resolvedIds.getValue(p.itemId)
        backupQueries.mergeProgress(targetId, p.positionMs, p.place, p.fraction, p.updatedAtMs)
    }
    for (play in snapshot.plays) {
        val targetId = resolvedIds.getValue(play.itemId)
        backupQueries.insertPlayIgnore(targetId, play.startedAtMs, play.playedMs)
    }
    for (list in snapshot.lists) {
        val universe = requireNotNull(universeFromCode(list.universe)).name.lowercase()
        localLists[list.id]?.let { require(it.universe == universe) }
        backupQueries.insertListIgnore(
            list.id,
            universe,
            cleanText(list.title),
            list.createdAtMs,
            list.updatedAtMs,
        )
        var nextPos = (listMaxPos[list.id] ?: -1L) + 1L
        for (entry in list.entries) {
            val targetId = resolvedIds.getValue(entry.itemId)
            val existing = localEntries[entry.id]
            if (existing != null) {
                require(existing.list_id == list.id)
                require(
                    existing.item_id == targetId ||
                        existing.item_id in previousOwners[entry.itemId].orEmpty(),
                )
            } else {
                backupQueries.insertEntryIgnore(
                    entry.id,
                    list.id,
                    targetId,
                    nextPos,
                    entry.addedAtMs,
                )
                nextPos++
            }
        }
    }
    for (p in snapshot.pins) {
        if (p.itemId != null) listsQueries.pinItem(resolvedIds.getValue(p.itemId))
        else listsQueries.pinList(p.listId!!)
    }
    for (r in snapshot.refused) {
        val targetId = resolvedIds.getValue(r.itemId)
        backupQueries.mergeRefused(targetId, r.pluginId, r.checkedAtMs)
    }
    for (m in snapshot.merged) {
        val targetId = resolvedIds.getValue(m.newId)
        if (m.oldId != targetId && m.oldId !in localItems) {
            backupQueries.insertMergedIgnore(m.oldId, targetId)
        }
    }

    joinRestored()
}
