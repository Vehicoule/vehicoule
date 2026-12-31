package org.vehicoule.engine.backup

import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.engine.Database
import org.vehicoule.engine.Described
import org.vehicoule.engine.Match
import org.vehicoule.engine.compare
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.library.recomputeAlbum
import org.vehicoule.engine.merge
import org.vehicoule.engine.reindex
import org.vehicoule.engine.sharing.candidateKeys

internal fun Tables.joinRestored() {
    joinRestoredParents()
    val (restored, files) = joinCandidates() ?: return
    for ((old, new) in uniqueMatches(restored, files)) applyRestoredJoin(old, new)
}

internal suspend fun joinRestoredAfterScan(database: Database) {
    joinRestoredParentsAfterScan(database)
    val (restored, files) = database.use { joinCandidates() } ?: return
    for (chunk in uniqueMatches(restored, files).chunked(500)) {
        database.use { for ((old, new) in chunk) applyRestoredJoin(old, new) }
    }
}

private fun Tables.joinCandidates(): Pair<List<Item>, List<Item>>? {
    val restored = backupQueries.restoredTracks().executeAsList()
    if (restored.isEmpty()) return null
    val files = backupQueries.presentTracks().executeAsList()
    if (files.isEmpty()) return null
    return items(restored.map(::ItemId)) to items(files.map(::ItemId))
}

// Count both ways. An ambiguous song still rules out every file it matched.
private fun uniqueMatches(restored: List<Item>, files: List<Item>): List<Pair<ItemId, ItemId>> {
    val byKey = mutableMapOf<String, MutableList<Described>>()
    for (file in files) {
        val described = Described(file)
        for (key in candidateKeys(file)) byKey.getOrPut(key) { mutableListOf() } += described
    }
    val claimed = hashSetOf<ItemId>()
    val ambiguous = hashSetOf<ItemId>()
    val pairs = mutableListOf<Pair<ItemId, ItemId>>()
    for (song in restored) {
        val described = Described(song)
        val seen = hashSetOf<ItemId>()
        var first: ItemId? = null
        var several = false
        for (key in candidateKeys(song)) {
            for (file in byKey[key].orEmpty()) {
                val fileId = file.item.id
                if (
                    song.id == fileId || !seen.add(fileId) || compare(described, file) != Match.SURE
                )
                    continue
                if (!claimed.add(fileId)) ambiguous += fileId
                if (first == null) first = fileId else several = true
            }
        }
        if (!several && first != null) pairs += song.id to first
    }
    return pairs.filterNot { it.second in ambiguous }
}

private fun Tables.applyRestoredJoin(restoredId: ItemId, fileId: ItemId) {
    if (!backupQueries.isRestored(restoredId.value).executeAsOne()) return
    if (!itemQueries.exists(restoredId.value).executeAsOne()) return
    if (!itemQueries.exists(fileId.value).executeAsOne()) return
    if (mergeQueries.hasDownload(restoredId.value).executeAsOne()) {
        if (mergeQueries.hasDownload(fileId.value).executeAsOne()) return
        val fileParent = backupQueries.parentOf(fileId.value).executeAsOneOrNull()?.parent_id
        backupQueries.moveRefused(new = restoredId.value, old = fileId.value)
        // Its album and artists here are those of the file.
        if (fileParent != null) backupQueries.takePlace(new = restoredId.value, old = fileId.value)
        backupQueries.takeDuration(new = restoredId.value, old = fileId.value)
        if (creditQueries.hasCreators(fileId.value).executeAsOne()) {
            backupQueries.dropCreators(restoredId.value)
            backupQueries.takeCreators(new = restoredId.value, old = fileId.value)
        }
        reindex(restoredId.value)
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
