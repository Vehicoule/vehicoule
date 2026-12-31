package org.vehicoule.engine

import kotlin.uuid.Uuid
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables

/** The same for the same source, in every list, after a restart and on another device. */
internal fun itemId(source: Source): ItemId {
    val name = "${source.plugin.length}:${source.plugin}${source.id}"
    return namedId(name)
}

internal fun namedId(name: String): ItemId {
    val bytes = sha256(name.encodeToByteArray()).copyOf(16)
    // The two marks of a UUID, version 8: made by a rule of our own.
    bytes[6] = (bytes[6].toInt() and 0x0f or 0x80).toByte()
    bytes[8] = (bytes[8].toInt() and 0x3f or 0x80).toByte()
    return ItemId(Uuid.fromByteArray(bytes).toString())
}

internal fun newItemId() = ItemId(Uuid.random().toString())

/** The row this item already has. */
internal fun Tables.known(item: Item): ItemId? {
    val source = item.source
    if (source != null) {
        return sourceQueries.itemOf(source.plugin, source.id).executeAsOneOrNull()?.let(::ItemId)
    }
    return item.id.takeIf { itemQueries.exists(it.value).executeAsOne() }
        ?: mergeQueries.mergedInto(item.id.value).executeAsOneOrNull()?.let(::ItemId)
}

/**
 * Gives the item a row, on the first thing the user does with it, and returns the ID to use from
 * now on.
 *
 * On an item that is already there it only fills what was missing: a short search result never
 * replaces a complete one. Its creators and parent that open a page get a row too.
 */
internal fun Tables.keep(item: Item): ItemId {
    val source = item.source
    val known = source?.let { sourceQueries.itemOf(it.plugin, it.id).executeAsOneOrNull() }
    val there = itemQueries.exists(known ?: item.id.value).executeAsOne()
    // It came from here: there is nothing to add. A queue may hold 5,000 of them.
    if (there && source == null) return item.id
    val merged =
        if (known == null) mergeQueries.mergedInto(item.id.value).executeAsOneOrNull() else null
    if (source == null && merged != null) return ItemId(merged)
    val id =
        when {
            known != null -> known
            // Made from this source once, which was then given to another item or refused by the
            // user.
            (there || merged != null) && source != null -> newItemId().value
            else -> item.id.value
        }
    if (known == null) write(id, item) else fill(id, item)
    if (source != null && known == null) sourceQueries.put(source.plugin, source.id, id, "origin")
    return ItemId(id)
}

/**
 * Replaces what the item is, when its own file says so. What the user did is elsewhere and stays.
 */
internal fun Tables.rewrite(id: ItemId, item: Item) {
    creditQueries.clearCreators(id.value)
    creditQueries.clearCodes(id.value)
    write(id.value, item)
}

/** In the order of [ids]. Those that are not there are left out. */
internal fun Tables.items(ids: List<ItemId>): List<Item> {
    val found =
        ids.distinct().chunked(500).flatMap { part ->
            val names = part.map { it.value }
            val creators = creditQueries.creatorsOf(names).executeAsList().groupBy { it.item_id }
            val codes =
                creditQueries
                    .codesOf(names)
                    .executeAsList()
                    .groupBy({ it.item_id }, { it.name to it.value_ })
            itemQueries.items(names).executeAsList().map { row ->
                Item(
                    id = ItemId(row.id),
                    universe = Universe.valueOf(row.universe.uppercase()),
                    kind = Kind.valueOf(row.kind.uppercase()),
                    title = row.title,
                    section = row.section?.let { Section.valueOf(it.uppercase()) },
                    creators =
                        creators[row.id].orEmpty().map {
                            Creator(it.name, it.person_id?.let(::ItemId))
                        },
                    durationMs = row.duration_ms,
                    year = row.year?.toInt(),
                    cover = row.cover?.let { Cover(it, row.cover_small) },
                    codes = codes[row.id].orEmpty().toMap().let(::codes),
                    parent = row.parent_title?.let { Parent(it, row.parent_id?.let(::ItemId)) },
                    number = row.number?.toInt(),
                    group = row.group_number?.toInt(),
                    count = row.count?.toInt(),
                    explicit = row.explicit?.let { it != 0L },
                )
            }
        }
    val byId = found.associateBy { it.id }
    return ids.mapNotNull(byId::get)
}

private fun Tables.write(id: String, item: Item) {
    itemQueries.put(
        id,
        item.universe.name.lowercase(),
        item.kind.name.lowercase(),
        item.title,
        fold(item.title),
    )
    fill(id, item)
}

private fun Tables.fill(id: String, item: Item) {
    val parent = item.parent
    val parentId = parent?.let { page(it.id, it.source, it.title, item, parentKind(item.kind)) }
    itemQueries.fill(
        section = item.section?.name?.lowercase(),
        parentId = parentId,
        parentTitle = parent?.title,
        number = item.number?.toLong(),
        group = item.group?.toLong(),
        count = item.count?.toLong(),
        year = item.year?.toLong(),
        duration = item.durationMs,
        explicit = item.explicit?.let { if (it) 1L else 0L },
        // Both or none, so that the small one always shows the same picture.
        coverSmall = item.cover?.small,
        cover = item.cover?.large,
        id = id,
    )
    val existing = creditQueries.creatorsOf(listOf(id)).executeAsList()
    if (existing.isEmpty()) {
        item.creators.forEachIndexed { i, creator ->
            creditQueries.addCreator(
                id,
                i.toLong(),
                creator.name,
                page(creator.person, creator.source, creator.name, item, Kind.PERSON),
            )
        }
    } else if (existing.any { it.person_id == null } && item.creators.isNotEmpty()) {
        val incoming = item.creators.associateBy { it.name.lowercase() }
        for (row in existing) {
            if (row.person_id != null) continue
            val creator = incoming[row.name.lowercase()] ?: continue
            val personId = page(creator.person, creator.source, creator.name, item, Kind.PERSON)
            if (personId != null) {
                creditQueries.fillCreatorPerson(personId, id, row.position)
            }
        }
    }
    for ((name, value) in codes(item.codes)) creditQueries.addCode(id, name, value)
    reindex(id)
}

/** What search finds it by, once its creators and its parent are written. */
internal fun Tables.reindex(id: String) {
    itemQueries.unindex(id)
    itemQueries.index(
        creditQueries.creatorsOf(listOf(id)).executeAsList().joinToString(" ") { it.name },
        id,
    )
}

/** The row of a creator or a parent, when it can be opened. */
private fun Tables.page(
    id: ItemId?,
    source: Source?,
    title: String,
    of: Item,
    kind: Kind?,
): String? =
    when {
        kind == null -> null
        source != null ->
            keep(Item(id ?: itemId(source), of.universe, kind, title, source = source)).value
        id != null && itemQueries.exists(id.value).executeAsOne() -> id.value
        id != null -> mergeQueries.mergedInto(id.value).executeAsOneOrNull()
        else -> null
    }

private fun parentKind(kind: Kind): Kind? =
    when (kind) {
        Kind.TRACK -> Kind.ALBUM
        Kind.SEASON,
        Kind.EPISODE -> Kind.SERIES
        Kind.BOOK,
        Kind.CHAPTER -> Kind.BOOK
        else -> null
    }

internal fun codes(codes: Codes): Map<String, String> =
    listOf(
            "isrc" to codes.isrc,
            "upc" to codes.upc,
            "isbn" to codes.isbn,
            "imdb" to codes.imdb,
            "tmdb" to codes.tmdb,
            "musicbrainz" to codes.musicbrainz,
        )
        .mapNotNull { (name, value) -> value?.let { name to it } }
        .toMap()

internal fun codes(named: Map<String, String>) =
    Codes(
        named["isrc"],
        named["upc"],
        named["isbn"],
        named["imdb"],
        named["tmdb"],
        named["musicbrainz"],
    )
