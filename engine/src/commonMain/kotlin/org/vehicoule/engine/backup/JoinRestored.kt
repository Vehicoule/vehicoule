package org.vehicoule.engine.backup

import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.Match
import org.vehicoule.engine.codes
import org.vehicoule.engine.compare
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.library.recomputeAlbum
import org.vehicoule.engine.merge

/**
 * Kinds currently joined with local files on restore and scan. Extending to albums or artists later
 * only requires adding them here and any kind-specific cleanup in [applyRestoredJoin].
 */
private val JoinableKinds: Set<Kind> = setOf(Kind.TRACK)
private val JoinableKindNames: List<String> = JoinableKinds.map { it.name.lowercase() }
private const val MergeChunkSize = 500

internal fun Tables.joinRestored() {
    joinRestoredParents()
    val loaded = loadJoinCandidates() ?: return
    val pairs = findUnambiguousPairs(loaded.restored, loaded.files)
    for ((restoredId, fileId) in pairs) {
        applyRestoredJoin(restoredId, fileId)
    }
}

internal suspend fun joinRestoredAfterScan(database: Database) {
    joinRestoredParentsAfterScan(database)
    val loaded = database.use { loadJoinCandidates() } ?: return
    val pairs = findUnambiguousPairs(loaded.restored, loaded.files)
    if (pairs.isEmpty()) return
    for (chunk in pairs.chunked(MergeChunkSize)) {
        database.use {
            for ((restoredId, fileId) in chunk) {
                applyRestoredJoin(restoredId, fileId)
            }
        }
    }
}

private class Candidate(val item: Item, val sortTitle: String)

private class LoadedCandidates(val restored: List<Candidate>, val files: List<Candidate>)

private data class TitleKey(val universe: Universe, val kind: Kind, val sortTitle: String)

private data class CodeKey(
    val universe: Universe,
    val kind: Kind,
    val name: String,
    val value: String,
)

private fun Tables.loadJoinCandidates(): LoadedCandidates? {
    if (backupQueries.anyRestoredOfKinds(JoinableKindNames).executeAsOneOrNull() == null) {
        return null
    }
    val restoredRows = backupQueries.restoredItemsOfKinds(JoinableKindNames).executeAsList()
    if (restoredRows.isEmpty()) return null
    val fileRows = backupQueries.presentFileItemsOfKinds(JoinableKindNames).executeAsList()
    if (fileRows.isEmpty()) return null

    val restoredCreators =
        backupQueries
            .restoredCreatorsOfKinds(JoinableKindNames)
            .executeAsList()
            .groupBy(
                { it.item_id },
                { Creator(it.name) },
            )
    val restoredCodes =
        backupQueries
            .restoredCodesOfKinds(JoinableKindNames)
            .executeAsList()
            .groupBy(
                { it.item_id },
                { it.name to it.value_ },
            )
    val fileCreators =
        backupQueries
            .presentFileCreatorsOfKinds(JoinableKindNames)
            .executeAsList()
            .groupBy(
                { it.item_id },
                { Creator(it.name) },
            )
    val fileCodes =
        backupQueries
            .presentFileCodesOfKinds(JoinableKindNames)
            .executeAsList()
            .groupBy(
                { it.item_id },
                { it.name to it.value_ },
            )

    val restored = restoredRows.map { row ->
        Candidate(
            item =
                Item(
                    id = ItemId(row.id),
                    universe = Universe.valueOf(row.universe.uppercase()),
                    kind = Kind.valueOf(row.kind.uppercase()),
                    title = row.title,
                    section = row.section?.let { Section.valueOf(it.uppercase()) },
                    creators = restoredCreators[row.id].orEmpty(),
                    durationMs = row.duration_ms,
                    year = row.year?.toInt(),
                    codes = codes(restoredCodes[row.id].orEmpty().toMap()),
                    parent = row.parent_title?.let(::Parent),
                    number = row.number?.toInt(),
                    group = row.group_number?.toInt(),
                    count = row.count?.toInt(),
                    explicit = row.explicit?.let { it != 0L },
                ),
            sortTitle = row.sort_title,
        )
    }
    val files = fileRows.map { row ->
        Candidate(
            item =
                Item(
                    id = ItemId(row.id),
                    universe = Universe.valueOf(row.universe.uppercase()),
                    kind = Kind.valueOf(row.kind.uppercase()),
                    title = row.title,
                    section = row.section?.let { Section.valueOf(it.uppercase()) },
                    creators = fileCreators[row.id].orEmpty(),
                    durationMs = row.duration_ms,
                    year = row.year?.toInt(),
                    codes = codes(fileCodes[row.id].orEmpty().toMap()),
                    parent = row.parent_title?.let(::Parent),
                    number = row.number?.toInt(),
                    group = row.group_number?.toInt(),
                    count = row.count?.toInt(),
                    explicit = row.explicit?.let { it != 0L },
                ),
            sortTitle = row.sort_title,
        )
    }
    return LoadedCandidates(restored, files)
}

/**
 * Returns only strictly 1-to-1 unambiguous `Match.SURE` pairs (restored -> file). If one restored
 * item matches multiple files, or multiple restored items match one file, none of them is joined.
 */
private fun findUnambiguousPairs(
    restored: List<Candidate>,
    files: List<Candidate>,
): List<Pair<ItemId, ItemId>> {
    val filesByTitle = HashMap<TitleKey, MutableList<Candidate>>(files.size)
    val filesByCode = HashMap<CodeKey, MutableList<Candidate>>()
    for (file in files) {
        val item = file.item
        filesByTitle.getOrPut(TitleKey(item.universe, item.kind, file.sortTitle)) {
            ArrayList(2)
        } += file
        for ((name, value) in codes(item.codes)) {
            filesByCode.getOrPut(CodeKey(item.universe, item.kind, name, value.lowercase())) {
                ArrayList(2)
            } += file
        }
    }

    val filesForRestored = LinkedHashMap<ItemId, MutableSet<ItemId>>()
    val restoredForFile = HashMap<ItemId, MutableSet<ItemId>>()
    val checkedFiles = HashSet<ItemId>()

    for (cand in restored) {
        val rItem = cand.item
        checkedFiles.clear()
        val byTitle = filesByTitle[TitleKey(rItem.universe, rItem.kind, cand.sortTitle)]
        if (byTitle != null) {
            for (file in byTitle) {
                val fId = file.item.id
                if (fId != rItem.id && checkedFiles.add(fId)) {
                    if (compare(rItem, file.item) == Match.SURE) {
                        filesForRestored.getOrPut(rItem.id) { LinkedHashSet(2) } += fId
                        restoredForFile.getOrPut(fId) { LinkedHashSet(2) } += rItem.id
                    }
                }
            }
        }
        for ((name, value) in codes(rItem.codes)) {
            val byCode = filesByCode[CodeKey(rItem.universe, rItem.kind, name, value.lowercase())]
            if (byCode != null) {
                for (file in byCode) {
                    val fId = file.item.id
                    if (fId != rItem.id && checkedFiles.add(fId)) {
                        if (compare(rItem, file.item) == Match.SURE) {
                            filesForRestored.getOrPut(rItem.id) { LinkedHashSet(2) } += fId
                            restoredForFile.getOrPut(fId) { LinkedHashSet(2) } += rItem.id
                        }
                    }
                }
            }
        }
    }

    val pairs = ArrayList<Pair<ItemId, ItemId>>()
    for ((restoredId, matchedFiles) in filesForRestored) {
        if (matchedFiles.size != 1) continue
        val fileId = matchedFiles.first()
        if (restoredForFile[fileId]?.size == 1) {
            pairs += restoredId to fileId
        }
    }
    return pairs
}

private fun Tables.applyRestoredJoin(restoredId: ItemId, fileId: ItemId) {
    if (!backupQueries.isRestored(restoredId.value).executeAsOne()) return
    if (!itemQueries.exists(restoredId.value).executeAsOne()) return
    if (!itemQueries.exists(fileId.value).executeAsOne()) return
    if (mergeQueries.hasDownload(restoredId.value).executeAsOne()) {
        if (mergeQueries.hasDownload(fileId.value).executeAsOne()) return
        val fileParent = backupQueries.parentOf(fileId.value).executeAsOneOrNull()?.parent_id
        backupQueries.moveRefused(new = restoredId.value, old = fileId.value)
        if (merge(old = fileId, new = restoredId)) {
            backupQueries.deleteRestored(restoredId.value)
            if (fileParent != null) recomputeAlbum(fileParent)
        }
    } else {
        backupQueries.moveRefused(new = fileId.value, old = restoredId.value)
        // Merging deletes restoredId, which cascades to delete its row in `restored`.
        merge(old = restoredId, new = fileId)
    }
}
