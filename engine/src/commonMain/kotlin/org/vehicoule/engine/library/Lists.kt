package org.vehicoule.engine.library

import kotlin.uuid.Uuid
import org.vehicoule.api.Cover
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Pin
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.newItemId

/** Those with a [wanted] title. */
internal fun Tables.readLists(
    universe: Universe,
    wanted: (title: String) -> Boolean = { true },
): List<UserList> {
    val lists =
        listsQueries.listsInUniverse(universe.name.lowercase()).executeAsList().filter {
            wanted(it.title)
        }
    if (lists.isEmpty()) return emptyList()
    val counts = HashMap<String, Int>(lists.size)
    val covers = HashMap<String, LinkedHashSet<Cover>>(lists.size)
    for (row in listsQueries.coversOf(lists.map { it.id }).executeAsList()) {
        counts[row.list_id] = (counts[row.list_id] ?: 0) + 1
        val large = row.cover ?: continue
        val set = covers.getOrPut(row.list_id) { LinkedHashSet(4) }
        if (set.size < 4) set += Cover(large, row.cover_small)
    }
    return lists.map { row ->
        UserList(
            id = ItemId(row.id),
            universe = Universe.valueOf(row.universe.uppercase()),
            title = row.title,
            count = counts[row.id] ?: 0,
            covers = covers[row.id]?.toList().orEmpty(),
        )
    }
}

internal fun Tables.readPins(universe: Universe): List<Pin> {
    val rows = listsQueries.pinsInUniverse(universe.name.lowercase()).executeAsList()
    if (rows.isEmpty()) return emptyList()
    val items = items(rows.mapNotNull { it.item_id?.let(::ItemId) }).associateBy { it.id.value }
    val lists = readLists(universe).associateBy { it.id.value }
    return rows.mapNotNull { row ->
        items[row.item_id]?.let(Pin::OfItem) ?: lists[row.list_id]?.let(Pin::OfList)
    }
}

internal fun Tables.readEntries(list: ItemId): List<Entry> {
    val rows = listsQueries.entriesOf(list.value).executeAsList()
    if (rows.isEmpty()) return emptyList()
    val byId = items(rows.map { ItemId(it.item_id) }).associateBy { it.id }
    return rows.mapNotNull { row ->
        byId[ItemId(row.item_id)]?.let { Entry(EntryId(row.id), it) }
    }
}

internal fun Tables.createUserList(
    universe: Universe,
    title: String,
    items: List<Item>,
    nowMs: Long,
): ItemId {
    val listId = newItemId()
    listsQueries.insertList(listId.value, universe.name.lowercase(), title, nowMs, nowMs)
    var pos = 0L
    for (item in items) {
        if (item.universe != universe) continue
        val id = keep(item)
        listsQueries.insertEntry(Uuid.random().toString(), listId.value, id.value, pos++, nowMs)
    }
    return listId
}

internal fun Tables.addItemsToList(list: ItemId, items: List<Item>, nowMs: Long) {
    if (items.isEmpty()) return
    val uniName = listsQueries.listUniverse(list.value).executeAsOneOrNull() ?: return
    val universe = Universe.valueOf(uniName.uppercase())
    val matching = items.filter { it.universe == universe }
    if (matching.isEmpty()) return
    var pos = listsQueries.nextPosition(list.value).executeAsOne()
    for (item in matching) {
        val id = keep(item)
        listsQueries.insertEntry(Uuid.random().toString(), list.value, id.value, pos++, nowMs)
    }
    listsQueries.touchList(nowMs, list.value)
}

internal fun Tables.removeEntriesFromList(entries: Set<EntryId>, nowMs: Long) {
    if (entries.isEmpty()) return
    val rawIds = entries.map { it.value }
    val affectedLists = LinkedHashSet<String>()
    for (chunk in rawIds.chunked(500)) {
        affectedLists += listsQueries.listsOfEntries(chunk).executeAsList()
    }
    if (affectedLists.isEmpty()) return
    for (chunk in rawIds.chunked(500)) {
        listsQueries.deleteEntries(chunk)
    }
    for (listId in affectedLists) {
        compactPositions(listId)
        listsQueries.touchList(nowMs, listId)
    }
}

internal fun Tables.moveEntryInList(entry: EntryId, before: EntryId?, nowMs: Long) {
    if (entry == before) return
    val src = listsQueries.entryInfo(entry.value).executeAsOneOrNull() ?: return
    if (before != null) {
        val dst = listsQueries.entryInfo(before.value).executeAsOneOrNull() ?: return
        if (dst.list_id != src.list_id) return
    }
    val current = listsQueries.entryIds(src.list_id).executeAsList()
    val reordered = current.toMutableList()
    if (!reordered.remove(entry.value)) return
    if (before == null) {
        reordered.add(entry.value)
    } else {
        val target = reordered.indexOf(before.value)
        if (target < 0) return
        reordered.add(target, entry.value)
    }
    if (reordered == current) return
    reordered.forEachIndexed { index, id ->
        if (current[index] != id) listsQueries.setPosition(index.toLong(), id)
    }
    listsQueries.touchList(nowMs, src.list_id)
}

private fun Tables.compactPositions(listId: String) {
    listsQueries.entryIds(listId).executeAsList().forEachIndexed { index, id ->
        listsQueries.setPosition(index.toLong(), id)
    }
}
