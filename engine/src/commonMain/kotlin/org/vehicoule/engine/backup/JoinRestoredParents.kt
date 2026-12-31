package org.vehicoule.engine.backup

import org.vehicoule.api.ItemId
import org.vehicoule.engine.Database
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.library.recomputeAlbum
import org.vehicoule.engine.merge
import org.vehicoule.engine.online.plain

private const val ParentMergeChunkSize = 500

private data class ParentKey(
    val universe: String,
    val kind: String,
    val title: String,
    val artists: List<String>,
)

private class ParentJoin(val restoredId: ItemId, val localId: ItemId, val isAlbum: Boolean)

internal fun Tables.joinRestoredParents() {
    for (join in findParentJoins()) {
        applyParentJoin(join)
    }
}

internal suspend fun joinRestoredParentsAfterScan(database: Database) {
    val joins = database.use { findParentJoins() }
    if (joins.isEmpty()) return
    for (chunk in joins.chunked(ParentMergeChunkSize)) {
        database.use {
            for (join in chunk) {
                applyParentJoin(join)
            }
        }
    }
}

private fun Tables.findParentJoins(): List<ParentJoin> {
    if (backupParentsQueries.anyRestoredParents().executeAsOneOrNull() == null) return emptyList()
    backupParentsQueries.clearPresentRestoredAlbums()
    backupParentsQueries.clearPresentRestoredPersons()
    val restored = backupParentsQueries.restoredParents().executeAsList()
    if (restored.isEmpty()) return emptyList()

    val hasAlbums = restored.any { it.kind == "album" }
    val hasPersons = restored.any { it.kind == "person" }
    val restoredCreators =
        if (hasAlbums) {
            backupParentsQueries
                .restoredAlbumCreators()
                .executeAsList()
                .groupBy({ it.item_id }, { it.name })
        } else emptyMap()

    val restoredByKey = LinkedHashMap<ParentKey, MutableList<String>>(restored.size)
    for (row in restored) {
        val key = parentKey(row.universe, row.kind, row.title, restoredCreators[row.id]) ?: continue
        restoredByKey.getOrPut(key) { ArrayList(1) } += row.id
    }
    if (restoredByKey.isEmpty()) return emptyList()

    val localByKey = HashMap<ParentKey, MutableList<String>>()
    if (hasPersons) {
        for (row in backupParentsQueries.localPersons().executeAsList()) {
            val key = parentKey(row.universe, "person", row.title, null) ?: continue
            localByKey.getOrPut(key) { ArrayList(1) } += row.id
        }
    }
    if (hasAlbums) {
        val localCreators =
            backupParentsQueries
                .localAlbumCreators()
                .executeAsList()
                .groupBy({ it.item_id }, { it.name })
        for (row in backupParentsQueries.localAlbums().executeAsList()) {
            val key = parentKey(row.universe, "album", row.title, localCreators[row.id]) ?: continue
            localByKey.getOrPut(key) { ArrayList(1) } += row.id
        }
    }

    // Merge artists before albums so any download-flipped album keeps the final person_id.
    val persons = ArrayList<ParentJoin>()
    val albums = ArrayList<ParentJoin>()
    for ((key, restoredIds) in restoredByKey) {
        val restoredId = restoredIds.singleOrNull() ?: continue
        val localId = localByKey[key]?.singleOrNull() ?: continue
        if (restoredId == localId) continue
        val isAlbum = key.kind == "album"
        (if (isAlbum) albums else persons) +=
            ParentJoin(ItemId(restoredId), ItemId(localId), isAlbum)
    }
    return persons + albums
}

private fun parentKey(
    universe: String,
    kind: String,
    title: String,
    creators: List<String>?,
): ParentKey? {
    val plainTitle =
        plain(title).ifEmpty {
            return null
        }
    if (kind == "person") return ParentKey(universe, kind, plainTitle, emptyList())
    val artists = creators.orEmpty().map(::plain)
    if (artists.isEmpty() || artists.any(String::isEmpty)) return null
    return ParentKey(universe, kind, plainTitle, artists)
}

private fun Tables.applyParentJoin(join: ParentJoin) {
    val restored = join.restoredId.value
    val local = join.localId.value
    if (!backupQueries.isRestored(restored).executeAsOne()) return
    if (!itemQueries.exists(restored).executeAsOne() || !itemQueries.exists(local).executeAsOne()) {
        return
    }
    // Same rule as tracks: a downloaded item keeps its ID because its files live under it.
    if (mergeQueries.hasDownload(restored).executeAsOne()) {
        if (mergeQueries.hasDownload(local).executeAsOne()) return
        val creators =
            if (join.isAlbum) creditQueries.creatorsOf(listOf(local)).executeAsList()
            else emptyList()
        backupQueries.moveRefused(new = restored, old = local)
        if (merge(old = join.localId, new = join.restoredId)) {
            backupQueries.deleteRestored(restored)
            if (join.isAlbum) {
                creditQueries.clearCreators(restored)
                creators.forEachIndexed { i, c ->
                    creditQueries.addCreator(restored, i.toLong(), c.name, c.person_id)
                }
                recomputeAlbum(restored)
            }
        }
    } else {
        backupQueries.moveRefused(new = local, old = restored)
        merge(old = join.restoredId, new = join.localId)
    }
}
