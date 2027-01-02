package org.vehicoule.engine.library

import app.cash.sqldelight.ExecutableQuery
import app.cash.sqldelight.db.QueryResult
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Marks
import org.vehicoule.api.Parent
import org.vehicoule.api.Played
import org.vehicoule.api.Row
import org.vehicoule.api.Section
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Universe
import org.vehicoule.engine.codes
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.items
import org.vehicoule.engine.known

private const val SuggestedWindowMs = 30L * 86_400_000L
private const val SuggestedMinItems = 10
private val EmptyCodes = Codes()

internal fun Tables.readMarks(): Marks {
    val saved = HashSet<ItemId>()
    val liked = HashSet<ItemId>()
    val finished = HashSet<ItemId>()
    libraryQueries.allMarks().execute { cursor ->
        while (cursor.next().value) {
            val id = ItemId(cursor.getString(0)!!)
            if (cursor.getLong(1) != 0L) saved += id
            if (cursor.getLong(2) != 0L) liked += id
            if (cursor.getLong(3) != 0L) finished += id
        }
        QueryResult.Unit
    }
    return Marks(saved = saved, liked = liked, finished = finished)
}

internal fun Tables.readProgress(): Map<ItemId, Float> {
    val progress = HashMap<ItemId, Float>()
    libraryQueries.activeProgress().execute { cursor ->
        while (cursor.next().value) {
            progress[ItemId(cursor.getString(0)!!)] = cursor.getDouble(1)!!.toFloat()
        }
        QueryResult.Unit
    }
    return progress
}

internal fun Tables.readUnavailable(openers: Set<String>): Set<ItemId> =
    readIds(libraryQueries.unavailableIds(openers))

/** With the albums whose songs are all there. */
internal fun Tables.readOnDevice(): Set<ItemId> {
    val here = readIds(libraryQueries.onDeviceIds())
    val whole = HashMap<String, Boolean>()
    libraryQueries.scannedAlbumSongs().execute { cursor ->
        while (cursor.next().value) {
            val album = cursor.getString(0)!!
            whole[album] = whole[album] != false && ItemId(cursor.getString(1)!!) in here
        }
        QueryResult.Unit
    }
    for ((album, isWhole) in whole) if (isWhole) here += ItemId(album)
    return here
}

private fun readIds(query: ExecutableQuery<String>): MutableSet<ItemId> {
    val ids = HashSet<ItemId>()
    query.execute { cursor ->
        while (cursor.next().value) ids += ItemId(cursor.getString(0)!!)
        QueryResult.Unit
    }
    return ids
}

internal fun Tables.readShelf(
    shelf: Shelf,
    universe: Universe,
    kinds: Set<Kind>,
    sort: Sort,
    nowMs: Long,
): List<Item> {
    val uni = universe.name.lowercase()
    val kindNames = kinds.map { it.name.lowercase() }
    return when (shelf) {
        Shelf.SAVED,
        Shelf.LIKED,
        Shelf.DOWNLOADED,
        Shelf.DOWNLOADING,
        Shelf.PEOPLE -> readSortedShelf(shelf, universe, kindNames, sort)
        Shelf.RESUME -> {
            val ids =
                if (kindNames.isEmpty()) libraryQueries.resumeAll(uni).executeAsList()
                else libraryQueries.resumeKinds(uni, kindNames).executeAsList()
            items(ids.map(::ItemId))
        }
        Shelf.RECENT -> {
            val ids =
                if (kindNames.isEmpty()) libraryQueries.recentDirect(uni).executeAsList()
                else libraryQueries.recentRolledUp(uni, kindNames).executeAsList()
            items(ids.map(::ItemId))
        }
        Shelf.MOST_PLAYED -> {
            val ids =
                if (kindNames.isEmpty()) libraryQueries.mostPlayedDirect(uni).executeAsList()
                else libraryQueries.mostPlayedRolledUp(uni, kindNames).executeAsList()
            items(ids.map(::ItemId))
        }
        Shelf.SUGGESTED -> readSuggested(uni, kindNames, nowMs)
    }
}

internal fun Tables.savedIds(universe: Universe, kinds: Set<Kind>, sort: Sort): List<String> =
    libraryQueries
        .savedIds(
            universe.name.lowercase(),
            if (kinds.isEmpty()) 1L else 0L,
            kinds.map { it.name.lowercase() },
            if (sort == Sort.ADDED) 1L else 0L,
        )
        .executeAsList()

private class ShelfRow(
    val id: String,
    val kind: String,
    val section: String?,
    val title: String,
    val sortTitle: String,
    val parentId: String?,
    val parentTitle: String?,
    val number: Long?,
    val groupNumber: Long?,
    val count: Long?,
    val year: Long?,
    val durationMs: Long?,
    val explicit: Long?,
    val cover: String?,
    val coverSmall: String?,
    val addedAtMs: Long,
)

private fun Tables.readSortedShelf(
    shelf: Shelf,
    universe: Universe,
    kindNames: List<String>,
    sort: Sort,
): List<Item> {
    val uni = universe.name.lowercase()
    val all = if (kindNames.isEmpty()) 1L else 0L
    val mapper =
        {
            id: String,
            kind: String,
            section: String?,
            title: String,
            sortTitle: String,
            parentId: String?,
            parentTitle: String?,
            number: Long?,
            groupNumber: Long?,
            count: Long?,
            year: Long?,
            durationMs: Long?,
            explicit: Long?,
            cover: String?,
            coverSmall: String?,
            addedAtMs: Long? ->
            ShelfRow(
                id,
                kind,
                section,
                title,
                sortTitle,
                parentId,
                parentTitle,
                number,
                groupNumber,
                count,
                year,
                durationMs,
                explicit,
                cover,
                coverSmall,
                addedAtMs ?: 0L,
            )
        }
    val rows =
        when (shelf) {
            Shelf.SAVED -> libraryQueries.saved(uni, all, kindNames, mapper)
            Shelf.LIKED -> libraryQueries.liked(uni, all, kindNames, mapper)
            Shelf.DOWNLOADED -> libraryQueries.downloaded(uni, all, kindNames, mapper)
            Shelf.DOWNLOADING -> libraryQueries.downloading(uni, all, kindNames, mapper)
            Shelf.PEOPLE -> libraryQueries.people(uni, mapper)
            else -> error("unexpected shelf $shelf")
        }.executeAsList()
    if (rows.isEmpty()) return emptyList()

    val orderedRows =
        when (sort) {
            Sort.ADDED -> rows.sortedWith(compareBy({ -it.addedAtMs }, { it.sortTitle }, { it.id }))
            Sort.TITLE -> rows.sortedWith(compareBy({ it.sortTitle }, { it.id }))
            Sort.CREATOR -> rows
        }
    val hydrated = hydrate(orderedRows, universe)
    return if (sort == Sort.CREATOR) sortByCreator(hydrated, orderedRows) else hydrated
}

private fun Tables.readSuggested(
    universe: String,
    kindNames: List<String>,
    nowMs: Long,
): List<Item> {
    val cutoff = nowMs - SuggestedWindowMs
    val primary =
        if (kindNames.isEmpty()) {
            libraryQueries.suggestedPrimaryDirect(universe, cutoff).executeAsList()
        } else {
            libraryQueries.suggestedPrimaryRolledUp(universe, kindNames, cutoff).executeAsList()
        }
    val ids =
        if (primary.size >= SuggestedMinItems) {
            primary
        } else {
            val need = (SuggestedMinItems - primary.size).toLong()
            val fallback =
                if (kindNames.isEmpty()) {
                    libraryQueries.suggestedFallbackDirect(universe, need).executeAsList()
                } else {
                    libraryQueries
                        .suggestedFallbackRolledUp(universe, kindNames, need)
                        .executeAsList()
                }
            primary + fallback
        }
    return items(ids.map(::ItemId))
}

internal fun Tables.readHistory(universe: Universe): List<Played> {
    val rows = libraryQueries.historyOf(universe.name.lowercase()).executeAsList()
    if (rows.isEmpty()) return emptyList()
    val byId = items(rows.map { ItemId(it.item_id) }).associateBy { it.id }
    return rows.mapNotNull { row ->
        byId[ItemId(row.item_id)]?.let { Played(it, row.started_at_ms) }
    }
}

internal fun Tables.hasPresentFiles(details: Details): Boolean {
    val kind = details.item.kind
    if (kind != Kind.ALBUM && kind != Kind.PERSON) return false
    return details.content.items.any {
        folderQueries.firstPresentFile(it.id.value).executeAsOneOrNull() != null
    } ||
        details.rows.any { row ->
            row.items.any { album ->
                folderQueries.albumTrackStats(album.id.value).executeAsList().any { it.present }
            }
        }
}

internal fun Tables.readDetails(item: Item): Details {
    val stored = items(listOfNotNull(known(item))).singleOrNull() ?: return Details(item)
    return when (stored.kind) {
        Kind.ALBUM -> {
            val trackIds = libraryQueries.albumTracks(stored.id.value).executeAsList().map(::ItemId)
            Details(item = stored, content = ItemList(items(trackIds)), loading = false)
        }
        Kind.PERSON -> {
            val trackIds =
                libraryQueries.personTracks(stored.id.value).executeAsList().map(::ItemId)
            val albumIds =
                libraryQueries.personAlbums(stored.id.value).executeAsList().map(::ItemId)
            val albums = items(albumIds)
            val rows = if (albums.isNotEmpty()) listOf(Row("", albums)) else emptyList()
            Details(
                item = stored,
                content = ItemList(items(trackIds)),
                rows = rows,
                loading = false,
            )
        }
        else -> {
            val ids = libraryQueries.downloadedWith(stored.id.value).executeAsList().map(::ItemId)
            Details(item = stored, content = ItemList(items(ids)), loading = false)
        }
    }
}

/**
 * Hydrates shelf rows in at most 3 queries regardless of size, avoiding N/500 IN-clause loops on
 * 20,000-track shelves.
 */
private fun Tables.hydrate(rows: List<ShelfRow>, universe: Universe): List<Item> {
    val creators = HashMap<String, MutableList<Creator>>(rows.size * 2)
    val codeMap = HashMap<String, MutableMap<String, String>>()
    fun credit(item: String, name: String, person: String?) {
        creators.getOrPut(item) { ArrayList(1) } += Creator(name, person?.let(::ItemId))
    }
    fun code(item: String, name: String, value: String) {
        codeMap.getOrPut(item) { HashMap(2) }[name] = value
    }
    if (rows.size <= 500) {
        val ids = rows.map { it.id }
        creditQueries.creatorsOf(ids).executeAsList().forEach {
            credit(it.item_id, it.name, it.person_id)
        }
        creditQueries.codesOf(ids).executeAsList().forEach { code(it.item_id, it.name, it.value_) }
    } else {
        libraryQueries.allCreators().execute { cursor ->
            while (cursor.next().value) {
                credit(cursor.getString(0)!!, cursor.getString(1)!!, cursor.getString(2))
            }
            QueryResult.Unit
        }
        libraryQueries.allCodes().execute { cursor ->
            while (cursor.next().value) {
                code(cursor.getString(0)!!, cursor.getString(1)!!, cursor.getString(2)!!)
            }
            QueryResult.Unit
        }
    }
    return rows.map { row ->
        Item(
            id = ItemId(row.id),
            universe = universe,
            kind = Kind.valueOf(row.kind.uppercase()),
            title = row.title,
            section = row.section?.let { Section.valueOf(it.uppercase()) },
            creators = creators[row.id].orEmpty(),
            durationMs = row.durationMs,
            year = row.year?.toInt(),
            cover = row.cover?.let { Cover(it, row.coverSmall) },
            codes = codeMap[row.id]?.let(::codes) ?: EmptyCodes,
            parent = row.parentTitle?.let { Parent(it, row.parentId?.let(::ItemId)) },
            number = row.number?.toInt(),
            group = row.groupNumber?.toInt(),
            count = row.count?.toInt(),
            explicit = row.explicit?.let { it != 0L },
        )
    }
}

private fun sortByCreator(items: List<Item>, rows: List<ShelfRow>): List<Item> {
    class Key(
        val item: Item,
        val missingCreator: Boolean,
        val creator: String,
        val parent: String,
        val group: Int,
        val number: Int,
        val title: String,
    )
    return items
        .mapIndexed { index, item ->
            val first = item.creators.firstOrNull()?.name
            Key(
                item = item,
                missingCreator = first == null,
                creator = first?.let(::fold).orEmpty(),
                parent = item.parent?.title?.let(::fold).orEmpty(),
                group = item.group ?: 0,
                number = item.number ?: Int.MAX_VALUE,
                title = rows[index].sortTitle,
            )
        }
        .sortedWith(
            compareBy(
                { it.missingCreator },
                { it.creator },
                { it.parent },
                { it.group },
                { it.number },
                { it.title },
                { it.item.id.value },
            ),
        )
        .map { it.item }
}
