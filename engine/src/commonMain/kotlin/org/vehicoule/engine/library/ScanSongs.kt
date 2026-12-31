package org.vehicoule.engine.library

import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Universe
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Tags
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.keep
import org.vehicoule.engine.newItemId
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.rewrite

internal class ScannedSong(val root: String, val file: FoundFile, val tags: Tags) {
    val title =
        tags.title?.let(::cleanTag)
            ?: cleanTag(file.name.substringBeforeLast('.'))
            ?: cleanTag(file.name)
            ?: "Untitled"
    val foldedTitle by lazy { fold(title) }
    val artist = tags.artist?.let(::cleanTag)
    val foldedArtists by lazy { foldArtists(artist.orEmpty()) }
    val album = tags.album?.let(::cleanTag)
    val albumArtist = tags.albumArtist?.let(::cleanTag)
    val albumKey = album?.let { albumKey(it, albumArtist, file.parent) }
    var cover: Cover? = null
}

private fun cleanTag(text: String): String? = cleanText(text).trim().ifEmpty { null }

internal fun matchSongs(
    songs: List<ScannedSong>,
    known: Map<String, KnownFile>,
    gone: List<KnownFile>,
    complete: Set<String>,
): Map<ScannedSong, KnownFile> {
    val matches = mutableMapOf<ScannedSong, KnownFile>()
    val candidates = gone.groupByTo(mutableMapOf()) { it.bytes }
    for (song in songs) {
        val here = known[song.file.location] ?: continue
        if (here.isSameSong(song)) matches[song] = here
        else if (song.root in complete) candidates.getOrPut(here.bytes) { mutableListOf() } += here
    }
    // A song at the same path with a new title is only a retag if the old one did not move away.
    val retags = matches.filter { (song, here) -> song.root in complete && !here.sameName(song) }
    if (retags.isNotEmpty()) {
        val originals = known.values.groupBy { Triple(it.bytes, it.sortTitle, it.foldedArtists) }
        val arrivals = songs.groupBy { Triple(it.file.bytes, it.foldedTitle, it.foldedArtists) }
        val moved = mutableListOf<Pair<ScannedSong, ScannedSong>>()
        for ((song, here) in retags) {
            val key = Triple(here.bytes, here.sortTitle, here.foldedArtists)
            if (originals[key]?.size != 1) continue
            val arrival = arrivals[key]?.singleOrNull() ?: continue
            if (arrival.file.location == here.location || !here.sameDuration(arrival)) continue
            if (arrival in matches && arrival !in retags) continue
            moved += song to arrival
        }
        for ((song, arrival) in moved) {
            matches.remove(song)?.let { here ->
                candidates.getOrPut(here.bytes) { mutableListOf() } += here
            }
            if (arrival in retags) {
                matches.remove(arrival)?.let { other ->
                    candidates.getOrPut(other.bytes) { mutableListOf() } += other
                }
            }
        }
    }
    // Reserve all name matches before considering a weaker duration-only match.
    for (byName in listOf(true, false)) {
        for (song in songs) {
            if (song in matches) continue
            val pool = candidates[song.file.bytes] ?: continue
            val moved =
                if (byName) {
                    pool
                        .asSequence()
                        .filter { it.sameName(song) && it.difference(song) <= 2_000L }
                        .minByOrNull { it.difference(song) }
                } else pool.singleOrNull { it.sameDuration(song) }
            if (moved != null) {
                matches[song] = moved
                pool.remove(moved)
            }
        }
    }
    return matches
}

internal fun Tables.storeSongs(
    songs: List<ScannedSong>,
    matches: Map<ScannedSong, KnownFile>,
    folderItems: MutableMap<String, FolderItemRef>,
    now: Long,
    affected: MutableSet<String> = mutableSetOf(),
) {
    for ((song, old) in matches) {
        if (old.location != song.file.location)
            folderQueries.deleteFileIfItem(old.location, old.itemId)
    }
    for (song in songs) {
        val file = song.file
        val tags = song.tags
        val matched = matches[song]
        val creators = resolveCreators(folderItems, splitArtists(song.artist))
        val album =
            song.album?.let {
                resolveAlbum(folderItems, it, song.albumArtist, file.parent, tags.year, now)
            }
        if (album != null) {
            affected += album.id
            val picture = song.cover
            if (album.cover == null && picture != null) {
                album.cover = picture
                folderQueries.setAlbumAndTracksCover(picture.large, picture.small, album.id)
            }
        }
        matched?.parentId?.let { affected += it }
        val id = matched?.itemId?.let(::ItemId) ?: newItemId()
        val item =
            Item(
                id = id,
                universe = Universe.MUSIC,
                kind = Kind.TRACK,
                title = song.title,
                creators = creators,
                durationMs = tags.durationMs,
                year = tags.year,
                cover = album?.cover ?: song.cover ?: matched?.cover,
                codes = Codes(isrc = tags.isrc?.let(::cleanTag)),
                parent = album?.let { Parent(checkNotNull(song.album), ItemId(it.id)) },
                number = tags.number,
                group = tags.disc,
            )
        if (matched != null) rewrite(id, item) else keep(item)
        // New, or back with a folder that had been removed.
        if (matched?.folder == null) {
            libraryQueries.markSaved(id.value, now)
            album?.let { libraryQueries.markSaved(it.id, now) }
        }
        folderQueries.setFileAside(file.location, id.value)
        folderQueries.putFile(file.location, song.root, id.value, file.bytes, file.modifiedAtMs)
    }
    for (album in affected) recomputeAlbum(album)
}
