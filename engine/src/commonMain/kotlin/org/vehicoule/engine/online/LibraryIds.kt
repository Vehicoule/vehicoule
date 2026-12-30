package org.vehicoule.engine.online

import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Row
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables

/**
 * What a plugin gave, with the IDs of the library for what is already there: an item found again
 * elsewhere shows its heart everywhere. An ID is never twice in the list.
 */
internal fun Tables.inLibrary(items: List<Item>): List<Item> {
    val sources =
        items.flatMapTo(mutableSetOf()) { item ->
            listOfNotNull(item.source, item.parent?.source) + item.creators.mapNotNull { it.source }
        }
    val ids = HashMap<Source, ItemId>()
    for ((plugin, places) in sources.groupBy({ it.plugin }, { it.id })) {
        for (part in places.chunked(500)) {
            for (row in onlineQueries.itemsOf(plugin, part).executeAsList()) {
                val source = Source(plugin, row.external_id)
                if (source !in ids) ids[source] = ItemId(row.item_id)
            }
        }
    }
    if (ids.isEmpty()) return items.distinctBy { it.id }
    return items
        .map { item ->
            item.copy(
                id = ids[item.source] ?: item.id,
                creators = item.creators.map { it.copy(person = ids[it.source] ?: it.person) },
                parent = item.parent?.let { it.copy(id = ids[it.source] ?: it.id) },
            )
        }
        .distinctBy { it.id }
}

internal fun Tables.rowsInLibrary(rows: List<Row>): List<Row> = rows.map {
    it.copy(items = inLibrary(it.items))
}

internal fun Item.belongsTo(asked: Universe) =
    universe == asked &&
        when (kind) {
            Kind.ALBUM,
            Kind.TRACK -> universe == Universe.MUSIC
            Kind.FILM,
            Kind.SERIES,
            Kind.SEASON,
            Kind.EPISODE -> universe == Universe.VIDEO
            Kind.BOOK,
            Kind.CHAPTER -> universe == Universe.BOOKS
            Kind.PERSON,
            Kind.PLAYLIST -> true
        }

internal fun Item.inside(parent: Kind) =
    when (parent) {
        Kind.ALBUM -> kind == Kind.TRACK
        Kind.SERIES -> kind == Kind.SEASON || kind == Kind.EPISODE
        Kind.SEASON -> kind == Kind.EPISODE
        Kind.BOOK -> kind == Kind.BOOK || kind == Kind.CHAPTER
        else -> true
    }

internal fun List<Row>.inUniverse(universe: Universe) = mapNotNull { row ->
    val items = row.items.filter { it.belongsTo(universe) }
    row.copy(items = items).takeIf { items.isNotEmpty() || row.items.isEmpty() }
}
