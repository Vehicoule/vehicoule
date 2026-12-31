package org.vehicoule.engine.library

import kotlin.math.abs
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.newItemId
import org.vehicoule.engine.online.plain
import org.vehicoule.engine.rewrite

internal class KnownFile(
    val location: String,
    val folder: String?,
    val bytes: Long,
    val modifiedAtMs: Long,
    val missing: Boolean,
    val itemId: String,
    val sortTitle: String,
    val foldedArtists: String,
    val durationMs: Long?,
    val parentId: String?,
    val cover: Cover?,
) {
    fun sameName(song: ScannedSong) =
        sortTitle == song.foldedTitle && foldedArtists == song.foldedArtists

    fun difference(song: ScannedSong) = abs((durationMs ?: 0L) - (song.tags.durationMs ?: 0L))

    fun sameDuration(song: ScannedSong) =
        (durationMs ?: 0L) > 0 && durationMs == song.tags.durationMs

    fun isSameSong(song: ScannedSong) =
        (sameName(song) && difference(song) <= 2_000L) || sameDuration(song)
}

internal class FolderItemRef(val id: String, var cover: Cover?)

internal fun toKnownFile(
    location: String,
    folder: String?,
    bytes: Long,
    modifiedAtMs: Long,
    missing: Long,
    itemId: String,
    sortTitle: String,
    durationMs: Long?,
    parentId: String?,
    cover: String?,
    coverSmall: String?,
    artists: String,
) =
    KnownFile(
        location = location,
        folder = folder,
        bytes = bytes,
        modifiedAtMs = modifiedAtMs,
        missing = missing != 0L,
        itemId = itemId,
        sortTitle = sortTitle,
        foldedArtists = foldArtists(artists),
        durationMs = durationMs,
        parentId = parentId,
        cover = cover?.let { Cover(it, coverSmall) },
    )

internal fun Tables.resolveCreators(
    folderItems: MutableMap<String, FolderItemRef>,
    names: List<String>,
): List<Creator> = names.map { name ->
    val key = "person\n${plain(name)}"
    val ref =
        folderItems.getOrPut(key) {
            val id = newItemId()
            keep(Item(id, Universe.MUSIC, Kind.PERSON, name))
            folderQueries.putFolderItem(key, id.value)
            FolderItemRef(id.value, null)
        }
    Creator(name, ItemId(ref.id))
}

internal fun albumKey(title: String, albumArtist: String?, parentFolder: String) =
    if (albumArtist != null) "album\n${plain(title)}\n${plain(albumArtist)}"
    else "album\n${plain(title)}\n/$parentFolder"

internal fun Tables.resolveAlbum(
    folderItems: MutableMap<String, FolderItemRef>,
    title: String,
    albumArtist: String?,
    parentFolder: String,
    year: Int?,
    nowMs: Long,
): FolderItemRef {
    val key = albumKey(title, albumArtist, parentFolder)
    return folderItems.getOrPut(key) {
        val id = newItemId()
        val creators =
            if (albumArtist != null) resolveCreators(folderItems, splitArtists(albumArtist))
            else emptyList()
        keep(
            Item(
                id = id,
                universe = Universe.MUSIC,
                kind = Kind.ALBUM,
                title = title,
                creators = creators,
                year = year,
                count = 0,
            ),
        )
        folderQueries.putFolderItem(key, id.value)
        libraryQueries.markSaved(id.value, nowMs)
        FolderItemRef(id.value, null)
    }
}

internal fun Tables.failFolder(problem: String, root: String) {
    val previous = folderQueries.folderProblem(root).executeAsOneOrNull() ?: return
    folderQueries.setFolderProblem(problem, root)
    if (previous.problem == null) {
        for (album in
            folderQueries.albumsInFolder(root).executeAsList().filterNotNull()) recomputeAlbum(
            album,
        )
    }
}

internal fun Tables.recomputeAlbum(albumId: String) {
    val stored = items(listOf(ItemId(albumId))).singleOrNull() ?: return
    if (stored.kind != Kind.ALBUM) return
    val stats = folderQueries.albumTrackStats(albumId).executeAsList()
    val presentCount = stats.count { it.present }
    val year =
        if (stats.isEmpty()) null else stats.map { it.year?.toInt() }.distinct().singleOrNull()
    val key = folderQueries.albumKeyOf(albumId).executeAsOneOrNull()
    val hasAlbumArtist = key != null && !key.substringAfterLast('\n').startsWith("/")
    val creators =
        if (hasAlbumArtist) {
            stored.creators
        } else {
            val trackItems = items(stats.map { ItemId(it.id) })
            val groups = trackItems.map { tr -> tr.creators.map { plain(it.name) } }.distinct()
            if (groups.size == 1 && groups[0].isNotEmpty()) trackItems.first().creators
            else emptyList()
        }
    if (stored.count == presentCount && stored.year == year && stored.creators == creators) return
    rewrite(stored.id, stored.copy(creators = creators, count = presentCount, year = year))
}

internal fun Tables.removeFolders(locations: Collection<String>, replace: () -> Unit = {}) {
    val trackIds =
        locations.flatMap { folderQueries.itemIdsInFolder(it).executeAsList() }.distinct()
    val albumIds = LinkedHashSet<String>()
    val personIds = LinkedHashSet<String>()
    for (chunk in trackIds.chunked(500)) {
        albumIds += folderQueries.parentsOfItems(chunk).executeAsList().filterNotNull()
        personIds += folderQueries.personsOfItems(chunk).executeAsList().filterNotNull()
    }
    for (chunk in albumIds.chunked(500)) {
        personIds += folderQueries.personsOfItems(chunk).executeAsList().filterNotNull()
    }
    for (location in locations) folderQueries.deleteFolder(location)
    replace()

    for (id in trackIds) pruneOrUnsave(id)
    for (albumId in albumIds) {
        if (!itemQueries.exists(albumId).executeAsOne()) continue
        if (!folderQueries.hasBackedChild(albumId).executeAsOne()) {
            if (folderQueries.hasChildItems(albumId).executeAsOne()) {
                if (!folderQueries.hasBacking(albumId).executeAsOne())
                    libraryQueries.unmarkSaved(albumId)
            } else {
                pruneOrUnsave(albumId)
            }
        }
        if (itemQueries.exists(albumId).executeAsOne()) recomputeAlbum(albumId)
    }
    for (personId in personIds) {
        if (!itemQueries.exists(personId).executeAsOne()) continue
        if (!folderQueries.hasCreatorReferences(personId).executeAsOne()) pruneOrUnsave(personId)
    }
}

private fun Tables.pruneOrUnsave(id: String) {
    if (folderQueries.hasBacking(id).executeAsOne()) return
    if (folderQueries.isTouched(id).executeAsOne()) libraryQueries.unmarkSaved(id)
    else itemQueries.delete(id)
}

internal fun splitArtists(artist: String?): List<String> =
    artist?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

internal fun foldArtists(raw: String): String = splitArtists(raw).joinToString(";") { fold(it) }
