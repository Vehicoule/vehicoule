package org.vehicoule.engine.backup

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Cover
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
import org.vehicoule.engine.sharing.MAX_CREATORS
import org.vehicoule.engine.sharing.MAX_DURATION_MS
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
    val latest = latestAllowed(now)
    fun clampDate(ms: Long) = ms.coerceIn(0L, latest)

    val touched = backupQueries.touchedIds().executeAsList().filter(::validId)
    val loaded = items(touched.map(::ItemId)).filter { cleanText(it.title).isNotEmpty() }
    val universes = HashMap<String, String>(loaded.size)
    for (item in loaded) universes[item.id.value] = universeCode(item.universe)
    val ids = universes.keys

    // Local file locations only exist in file. Only clean, portable plugin sources leave.
    val sources =
        backupQueries
            .backupSources()
            .executeAsList()
            .filter {
                it.item_id in ids &&
                    validId(it.plugin_id) &&
                    validId(it.external_id) &&
                    portableSource(it.external_id) &&
                    (it.decided_by == "origin" ||
                        it.decided_by == "match" ||
                        it.decided_by == "user")
            }
            .groupBy({ it.item_id }, { BackupSource(it.plugin_id, it.external_id, it.decided_by) })
            .mapValues { (_, list) -> list.distinctBy { it.key }.take(MAX_BACKUP_SMALL_LIST) }

    val exportedItems = loaded.map { item ->
        val clean =
            item.copy(
                title = cleanText(item.title),
                creators =
                    item.creators
                        .mapNotNull { c ->
                            cleanText(c.name).takeIf(String::isNotEmpty)?.let { name ->
                                c.copy(
                                    name = name,
                                    person =
                                        c.person?.takeIf { p -> p.value in ids && p != item.id },
                                )
                            }
                        }
                        .take(MAX_CREATORS),
                parent =
                    item.parent?.let { p ->
                        cleanText(p.title).takeIf(String::isNotEmpty)?.let { title ->
                            p.copy(
                                title = title,
                                id = p.id?.takeIf { pid -> pid.value in ids && pid != item.id },
                            )
                        }
                    },
                cover =
                    item.cover
                        ?.takeIf { publicAddress(it.large) }
                        ?.let { Cover(it.large, it.small?.takeIf(::publicAddress)) },
            )
        BackupItem(clean, sources[item.id.value].orEmpty())
    }

    val seenEntries = hashSetOf<String>()
    val entriesByList =
        backupQueries
            .allListEntries()
            .executeAsList()
            .groupBy({ it.list_id }, { BackupEntry(it.id, it.item_id, clampDate(it.added_at_ms)) })
    val exportedLists =
        backupQueries.allLists().executeAsList().mapNotNull { row ->
            if (!validId(row.id)) return@mapNotNull null
            val title =
                cleanText(row.title).ifEmpty {
                    return@mapNotNull null
                }
            val uni =
                runCatching { universeCode(Universe.valueOf(row.universe.uppercase())) }.getOrNull()
                    ?: return@mapNotNull null
            val entries =
                entriesByList[row.id].orEmpty().filter { e ->
                    validId(e.id) && universes[e.itemId] == uni && seenEntries.add(e.id)
                }
            BackupList(
                row.id,
                uni,
                title,
                clampDate(row.created_at_ms),
                clampDate(row.updated_at_ms),
                entries,
            )
        }
    val listIds = exportedLists.mapTo(hashSetOf()) { it.id }

    return BackupSnapshot(
        format = JsonPrimitive(1),
        madeAtMs = now.coerceAtLeast(0),
        items = exportedItems,
        marks =
            backupQueries.allMarks(::BackupMark).executeAsList().mapNotNull { m ->
                if (m.itemId !in ids) return@mapNotNull null
                val saved = m.savedAtMs?.let(::clampDate)
                val liked = m.likedAtMs?.let(::clampDate)
                val finished = m.finishedAtMs?.let(::clampDate)
                if (saved == null && liked == null && finished == null) null
                else BackupMark(m.itemId, saved, liked, finished)
            },
        progress =
            backupQueries.allProgress(::BackupProgress).executeAsList().mapNotNull { p ->
                if (p.itemId !in ids || !p.fraction.isFinite()) return@mapNotNull null
                BackupProgress(
                    p.itemId,
                    p.positionMs?.takeIf { it in 0L..MAX_DURATION_MS },
                    p.place?.takeIf(::validId),
                    p.fraction.coerceIn(0.0, 1.0),
                    clampDate(p.updatedAtMs),
                )
            },
        plays =
            backupQueries
                .allPlays(::BackupPlay)
                .executeAsList()
                .filter { it.itemId in ids }
                // The oldest are left out: the reader takes no more.
                .takeLast(MAX_BACKUP_LIST)
                .map { p ->
                    BackupPlay(
                        p.itemId,
                        clampDate(p.startedAtMs),
                        p.playedMs.coerceIn(0L, MAX_DURATION_MS),
                    )
                },
        lists = exportedLists,
        pins =
            backupQueries.allPins(::BackupPin).executeAsList().filter { p ->
                if (p.itemId != null) p.listId == null && p.itemId in ids else p.listId in listIds
            },
        refused =
            backupQueries.allRefused(::BackupRefused).executeAsList().mapNotNull { r ->
                if (r.itemId !in ids || !validId(r.pluginId)) return@mapNotNull null
                BackupRefused(r.itemId, r.pluginId, clampDate(r.checkedAtMs))
            },
        merged =
            backupQueries
                .allMergedRows(::BackupMerged)
                .executeAsList()
                .filter { validId(it.oldId) && it.oldId !in ids && it.newId in ids }
                .distinctBy { it.oldId },
        plugins =
            backupQueries.backupPlugins().executeAsList().mapNotNull {
                if (!validId(it.id)) return@mapNotNull null
                val name = cleanText(parseManifest(it.manifest)?.name.orEmpty()).ifEmpty { it.id }
                BackupPluginEntry(
                    it.id,
                    name,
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
    // One ID never says two things, here either.
    require(snapshot.lists.none { it.id in localItems || it.id in localMerged })
    require(snapshot.items.none { it.item.id.value in localLists })
    require(snapshot.merged.none { it.oldId in localLists })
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
    val inserted = hashSetOf<String>()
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
                inserted += backupId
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
        }
        if (targetId !in localFileItems) {
            backupQueries.insertRestoredIgnore(targetId)
        }
    }
    for (prepared in preparedItems) {
        val item = prepared.entry.item
        val targetId = resolvedIds.getValue(item.id.value)
        val parentTarget = item.parent?.id?.value?.let(resolvedIds::get)?.takeIf { it != targetId }
        if (parentTarget != null)
            backupQueries.fillParent(parentTarget, item.parent?.title, targetId)
        item.creators.forEachIndexed { index, creator ->
            val personTarget =
                creator.person?.value?.let(resolvedIds::get)?.takeIf { it != targetId }
            if (personTarget != null) {
                if (targetId in inserted) {
                    creditQueries.fillCreatorPerson(personTarget, targetId, index.toLong())
                } else {
                    backupQueries.fillCreatorPersonByName(personTarget, targetId, creator.name)
                }
            }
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
