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
import org.vehicoule.engine.online.playable

/** What is brought is inside them. */
internal val groupKinds = setOf(Kind.ALBUM, Kind.PLAYLIST, Kind.SERIES, Kind.SEASON)

/** A plugin that never says it is the last page. */
private const val MAX_PAGES = 500

/** All of it: a part of an album would look like the whole. */
internal suspend fun contents(
    group: Item,
    online: Online,
    details: (Item) -> Flow<Details>,
): Answer<List<Item>> {
    val found = ArrayList<Item>()
    val problem =
        try {
            readContents(group, online, details) { found += it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Problem.UNAVAILABLE
        }
    return if (problem == null) Answer.Ok(found) else Answer.Failed(problem)
}

/**
 * Gives what [group] holds, in order, page after page. Answers what stopped it before the end. Of a
 * person, only the songs. A page may say again what one before said: only a playlist holds the same
 * song twice on purpose.
 */
internal suspend fun readContents(
    group: Item,
    online: Online,
    read: (Item) -> Flow<Details>,
    seen: MutableSet<ItemId> = mutableSetOf(),
    onPage: suspend (List<Item>) -> Unit,
): Problem? {
    if (!seen.add(group.id)) return null
    val details = read(group).firstOrNull { !it.loading } ?: return null
    var page = details.content
    val given = HashSet<ItemId>()
    repeat(MAX_PAGES) {
        val found = ArrayList<Item>()
        for (item in page.items) {
            if (item.kind in playable) {
                if (given.add(item.id) || group.kind == Kind.PLAYLIST) found += item
            } else if (item.kind in groupKinds && group.kind != Kind.PERSON) {
                if (found.isNotEmpty()) onPage(found.toList())
                found.clear()
                readContents(item, online, read, seen, onPage)?.let {
                    return it
                }
            }
        }
        if (found.isNotEmpty()) onPage(found)
        // What the device knows is there even when the plugin could not answer.
        val next = page.next ?: return details.problem
        when (val more = online.more(next)) {
            is Answer.Failed -> return more.problem
            is Answer.Ok -> page = more.value
        }
    }
    return Problem.PLUGIN_FAILED
}
