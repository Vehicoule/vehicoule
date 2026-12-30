package org.vehicoule.engine.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.api.Section
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.DiskFull
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.codes
import org.vehicoule.engine.db.BackupPlugins
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.db.TouchedItems
import org.vehicoule.engine.db.User_list
import org.vehicoule.engine.fold
import org.vehicoule.engine.gzip
import org.vehicoule.engine.plugins.parseManifest
import org.vehicoule.engine.sharing.isValidHttpsUrl

private const val MAX_SAFETY_COPIES = 3
private const val TEMP_COPY_NAME = "backup-pending.tmp"
private val SAFETY_COPY_REGEX = Regex("backup-.+\\.json\\.gz")
private val STRUCTURED_COPY_REGEX = Regex("backup-(\\d+)-(\\d+)\\.json\\.gz")

internal class BackupStore(
    private val database: Database,
    private val files: OwnFiles?,
    private val now: () -> Long,
) {
    private val restoreLock = Mutex()

    suspend fun backup(): ByteArray {
        val raw = database.use { readRawSnapshot(now()) }
        val snapshot = buildSnapshot(raw)
        val json = encodeBackupJson(snapshot)
        return gzip(json.encodeToByteArray())
    }

    fun readBackup(file: ByteArray): Answer<BackupSummary> {
        val snapshot = parseBackup(file) ?: return Answer.Failed(Problem.UNAVAILABLE)
        return Answer.Ok(snapshot.toSummary())
    }

    suspend fun restore(file: ByteArray): Answer<Unit> = restoreLock.withLock {
        val snapshot = parseBackup(file) ?: return Answer.Failed(Problem.UNAVAILABLE)
        val preparedItems =
            snapshot.items.map { entry ->
                PreparedItem(
                    entry = entry,
                    sortTitle = fold(entry.item.title),
                    foldedCreators = fold(entry.item.creators.joinToString(" ") { it.name }),
                    foldedParent = fold(entry.item.parent?.title.orEmpty()),
                )
            }
        if (files != null) {
            val copyResult = writeSafetyCopy(files)
            if (copyResult is Answer.Failed) return copyResult
        }
        try {
            database.use { applyRestore(snapshot, preparedItems) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Answer.Failed(Problem.UNAVAILABLE)
        }
        Answer.Ok(Unit)
    }

    private suspend fun writeSafetyCopy(ownFiles: OwnFiles): Answer<Unit> {
        val safetyBytes = backup()
        val finalName =
            try {
                nextSafetyCopyName(ownFiles.list().keys, now().coerceAtLeast(0L))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return Answer.Failed(Problem.UNAVAILABLE)
            }
        var renamed = false
        try {
            ownFiles.write(TEMP_COPY_NAME).use { writer ->
                writer.write(safetyBytes)
                writer.sync()
            }
            ownFiles.rename(TEMP_COPY_NAME, finalName)
            renamed = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: DiskFull) {
            if (!renamed) deleteTempQuietly(ownFiles)
            return Answer.Failed(Problem.NO_SPACE)
        } catch (_: Exception) {
            if (!renamed) deleteTempQuietly(ownFiles)
            return Answer.Failed(Problem.UNAVAILABLE)
        }
        try {
            pruneSafetyCopies(ownFiles)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The new safety copy is already durably in place; pruning can finish on the next run.
        }
        return Answer.Ok(Unit)
    }

    private suspend fun deleteTempQuietly(ownFiles: OwnFiles) {
        try {
            ownFiles.delete(TEMP_COPY_NAME)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}
    }

    private suspend fun pruneSafetyCopies(ownFiles: OwnFiles) {
        val names = ownFiles.list().keys
        if (TEMP_COPY_NAME in names) ownFiles.delete(TEMP_COPY_NAME)
        val copies = names.filter(SAFETY_COPY_REGEX::matches).sorted()
        if (copies.size > MAX_SAFETY_COPIES) {
            for (old in copies.dropLast(MAX_SAFETY_COPIES)) {
                ownFiles.delete(old)
            }
        }
    }
}

private fun nextSafetyCopyName(existing: Set<String>, nowMs: Long): String {
    var maxTs = -1L
    var maxSeq = -1
    for (name in existing) {
        val match = STRUCTURED_COPY_REGEX.matchEntire(name) ?: continue
        val ts = match.groupValues[1].toLongOrNull() ?: continue
        val seq = match.groupValues[2].toIntOrNull() ?: continue
        if (ts > maxTs || (ts == maxTs && seq > maxSeq)) {
            maxTs = ts
            maxSeq = seq
        }
    }
    var ts = if (nowMs > maxTs) nowMs else maxTs
    var seq = if (nowMs > maxTs) 0 else maxSeq + 1
    while (true) {
        val candidate =
            "backup-${ts.toString().padStart(16, '0')}-${seq.toString().padStart(4, '0')}.json.gz"
        if (candidate !in existing) return candidate
        seq++
        if (seq > 9_999) {
            ts++
            seq = 0
        }
    }
}

private class RawSnapshot(
    val madeAtMs: Long,
    val items: List<TouchedItems>,
    val creators: Map<String, List<String>>,
    val codes: Map<String, List<Pair<String, String>>>,
    val sources: Map<String, List<BackupSource>>,
    val marks: List<BackupMark>,
    val progress: List<BackupProgress>,
    val plays: List<BackupPlay>,
    val lists: List<User_list>,
    val entries: Map<String, List<BackupEntry>>,
    val refused: List<BackupRefused>,
    val merged: List<BackupMerged>,
    val plugins: List<BackupPlugins>,
    val catalogues: List<String>,
)

private class PreparedItem(
    val entry: BackupItem,
    val sortTitle: String,
    val foldedCreators: String,
    val foldedParent: String,
)

private fun Tables.readRawSnapshot(madeAtMs: Long): RawSnapshot =
    RawSnapshot(
        madeAtMs = madeAtMs.coerceAtLeast(0L),
        items = backupQueries.touchedItems().executeAsList(),
        creators =
            backupQueries.touchedCreators().executeAsList().groupBy({ it.item_id }, { it.name }),
        codes =
            backupQueries
                .touchedCodes()
                .executeAsList()
                .groupBy({ it.item_id }, { it.name to it.value_ }),
        sources =
            backupQueries
                .touchedSources()
                .executeAsList()
                .groupBy(
                    { it.item_id },
                    { BackupSource(it.plugin_id, it.external_id, it.decided_by) },
                ),
        marks =
            backupQueries.allMarks().executeAsList().map {
                BackupMark(it.item_id, it.saved_at_ms, it.liked_at_ms, it.finished_at_ms)
            },
        progress =
            backupQueries.allProgress().executeAsList().map {
                BackupProgress(it.item_id, it.position_ms, it.place, it.fraction, it.updated_at_ms)
            },
        plays =
            backupQueries.allPlays().executeAsList().map {
                BackupPlay(it.item_id, it.started_at_ms, it.played_ms)
            },
        lists = backupQueries.allLists().executeAsList(),
        entries =
            backupQueries
                .allListEntries()
                .executeAsList()
                .groupBy({ it.list_id }, { BackupEntry(it.id, it.item_id, it.added_at_ms) }),
        refused =
            backupQueries.allRefused().executeAsList().map {
                BackupRefused(it.item_id, it.plugin_id, it.checked_at_ms)
            },
        merged = backupQueries.allMerged().executeAsList().map { BackupMerged(it.id, it.item_id) },
        plugins = backupQueries.backupPlugins().executeAsList(),
        catalogues = backupQueries.catalogueUrls().executeAsList(),
    )

private fun buildSnapshot(raw: RawSnapshot): BackupSnapshot {
    val items =
        raw.items.map { row ->
            val cover =
                row.cover?.takeIf(::isValidHttpsUrl)?.let { large ->
                    Cover(large, row.cover_small?.takeIf(::isValidHttpsUrl))
                }
            val item =
                Item(
                    id = ItemId(row.id),
                    universe = Universe.valueOf(row.universe.uppercase()),
                    kind = Kind.valueOf(row.kind.uppercase()),
                    title = row.title,
                    section = row.section?.let { Section.valueOf(it.uppercase()) },
                    creators = raw.creators[row.id].orEmpty().map(::Creator),
                    durationMs = row.duration_ms,
                    year = row.year?.toInt(),
                    cover = cover,
                    codes = codes(raw.codes[row.id].orEmpty().toMap()),
                    parent = row.parent_title?.let(::Parent),
                    number = row.number?.toInt(),
                    group = row.group_number?.toInt(),
                    count = row.count?.toInt(),
                    explicit = row.explicit?.let { it != 0L },
                )
            BackupItem(item, raw.sources[row.id].orEmpty())
        }
    val lists =
        raw.lists.map { row ->
            BackupList(
                id = row.id,
                universe = Universe.valueOf(row.universe.uppercase()),
                title = row.title,
                createdAtMs = row.created_at_ms,
                updatedAtMs = row.updated_at_ms,
                entries = raw.entries[row.id].orEmpty(),
            )
        }
    val plugins =
        raw.plugins.map { row ->
            val name = parseManifest(row.manifest)?.name?.takeIf(String::isNotBlank) ?: row.id
            BackupPluginEntry(
                id = row.id,
                name = name,
                catalogue = row.catalogue?.takeIf(::isValidHttpsUrl),
                order = row.position.toInt().coerceAtLeast(0),
                enabled = row.enabled != 0L,
            )
        }
    return BackupSnapshot(
        madeAtMs = raw.madeAtMs,
        items = items,
        marks = raw.marks,
        progress = raw.progress,
        plays = raw.plays,
        lists = lists,
        refused = raw.refused,
        merged = raw.merged,
        plugins = plugins,
        catalogues = raw.catalogues.filter(::isValidHttpsUrl),
    )
}

private fun Tables.applyRestore(snapshot: BackupSnapshot, preparedItems: List<PreparedItem>) {
    val localItems = backupQueries.allItemIds().executeAsList().toHashSet()
    val localFileItems = backupQueries.allFileItemIds().executeAsList().toHashSet()
    val localMerged = HashMap<String, String>()
    for (row in backupQueries.allMergedRows().executeAsList()) {
        localMerged[row.id] = row.item_id
    }
    val localSources = HashMap<Pair<String, String>, String>()
    for (row in backupQueries.allSourceRows().executeAsList()) {
        val key = row.plugin_id to row.external_id
        if (key !in localSources) localSources[key] = row.item_id
    }
    val localEntryIds = backupQueries.allEntryIds().executeAsList().toHashSet()
    val listMaxPos = HashMap<String, Long>()
    for (row in backupQueries.listMaxPositions().executeAsList()) {
        listMaxPos[row.list_id] = row.max_pos
    }

    val backupAliases = snapshot.merged.groupBy({ it.newId }, { it.oldId })

    fun resolveLocal(id: String): String? {
        var current = id
        repeat(16) {
            if (current in localItems) return current
            current = localMerged[current] ?: return null
        }
        return if (current in localItems) current else null
    }

    fun findExisting(entry: BackupItem): String? {
        val orderedSources =
            if (entry.sources.size <= 1) entry.sources
            else entry.sources.sortedByDescending { it.decidedBy == "origin" }
        for (source in orderedSources) {
            val mapped = localSources[source.pluginId to source.externalId] ?: continue
            resolveLocal(mapped)?.let {
                return it
            }
        }
        resolveLocal(entry.item.id.value)?.let {
            return it
        }
        for (alias in backupAliases[entry.item.id.value].orEmpty()) {
            resolveLocal(alias)?.let {
                return it
            }
        }
        return null
    }

    val resolvedIds = HashMap<String, String>(preparedItems.size)
    for (prepared in preparedItems) {
        val entry = prepared.entry
        val item = entry.item
        val backupId = item.id.value
        val existingId = findExisting(entry)
        val targetId =
            if (existingId != null) {
                if (backupId != existingId && backupId !in localItems) {
                    backupQueries.insertMergedIgnore(backupId, existingId)
                    if (backupId !in localMerged) localMerged[backupId] = existingId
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
                localItems += backupId
                backupId
            }
        resolvedIds[backupId] = targetId
        for (source in entry.sources) {
            backupQueries.insertSourceIgnore(
                source.pluginId,
                source.externalId,
                targetId,
                source.decidedBy,
            )
            val key = source.pluginId to source.externalId
            if (key !in localSources) localSources[key] = targetId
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
        backupQueries.insertListIgnore(
            list.id,
            list.universe.name.lowercase(),
            list.title,
            list.createdAtMs,
            list.updatedAtMs,
        )
        var nextPos = (listMaxPos[list.id] ?: -1L) + 1L
        for (entry in list.entries) {
            if (entry.id !in localEntryIds) {
                val targetId = resolvedIds.getValue(entry.itemId)
                backupQueries.insertEntryIgnore(
                    entry.id,
                    list.id,
                    targetId,
                    nextPos,
                    entry.addedAtMs,
                )
                localEntryIds += entry.id
                nextPos++
            }
        }
        if (nextPos > 0L) listMaxPos[list.id] = nextPos - 1L
    }
    for (r in snapshot.refused) {
        val targetId = resolvedIds.getValue(r.itemId)
        backupQueries.mergeRefused(targetId, r.pluginId, r.checkedAtMs)
    }
    for (m in snapshot.merged) {
        val targetId = resolvedIds.getValue(m.newId)
        if (m.oldId != targetId && m.oldId !in localItems) {
            backupQueries.insertMergedIgnore(m.oldId, targetId)
            if (m.oldId !in localMerged) localMerged[m.oldId] = targetId
        }
    }

    joinRestored()
}
