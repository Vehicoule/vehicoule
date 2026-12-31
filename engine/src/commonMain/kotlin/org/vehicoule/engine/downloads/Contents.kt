package org.vehicoule.engine.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Online
import org.vehicoule.api.Problem

/** What is brought is inside them. */
internal val groupKinds = setOf(Kind.ALBUM, Kind.PLAYLIST, Kind.SERIES, Kind.SEASON)

/** A plugin that never says it is the last page. */
private const val MAX_PAGES = 500

/** All of it, page after page: a part of an album would look like the whole. */
internal suspend fun contents(
    group: Item,
    online: Online,
    details: (Item) -> Flow<Details>,
): Answer<List<Item>> =
    try {
        contents(group, online, details, mutableSetOf())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Answer.Failed(Problem.UNAVAILABLE)
    }

private suspend fun contents(
    group: Item,
    online: Online,
    read: (Item) -> Flow<Details>,
    seen: MutableSet<ItemId>,
): Answer<List<Item>> {
    if (!seen.add(group.id)) return Answer.Ok(emptyList())
    val details = read(group).firstOrNull { !it.loading } ?: return Answer.Ok(emptyList())
    details.problem?.let {
        return Answer.Failed(it)
    }
    val found = ArrayList<Item>()
    var page = details.content
    repeat(MAX_PAGES) {
        for (item in page.items) {
            if (item.kind !in groupKinds) found += item
            else
                when (val inside = contents(item, online, read, seen)) {
                    is Answer.Failed -> return inside
                    is Answer.Ok -> found += inside.value
                }
        }
        val next = page.next ?: return Answer.Ok(found)
        when (val more = online.more(next)) {
            is Answer.Failed -> return more
            is Answer.Ok -> page = more.value
        }
    }
    return Answer.Failed(Problem.PLUGIN_FAILED)
}
