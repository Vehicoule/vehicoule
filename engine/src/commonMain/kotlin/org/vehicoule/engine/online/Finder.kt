package org.vehicoule.engine.online

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Problem
import org.vehicoule.engine.Choice
import org.vehicoule.engine.Database
import org.vehicoule.engine.choose
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.known
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.SearchQuery
import org.vehicoule.engine.plugins.itemListJson

internal const val DayMs = 86_400_000L

/** How long "nothing was found" is believed. */
internal const val NotFoundMs = 30 * DayMs

/** Finds an item again in a plugin it does not come from, and remembers what came out of it. */
internal class Finder(
    private val database: Database,
    private val runner: PluginRunner,
    private val now: () -> Long,
) {
    private val missing = Answer.Failed(Problem.NOT_FOUND)

    /** What is looked for now, by plugin and item: the second to come waits for the first. */
    private val searching = MutableStateFlow<Map<Pair<String, String>, Job>>(emptyMap())

    /**
     * The ID of [item] in [plugin]. [Problem.NOT_FOUND] when it is not there, or when only the user
     * can tell. With [touched], the item gets a row: the user did something with it.
     */
    suspend fun find(
        item: Item,
        plugin: Plugin,
        background: Boolean = false,
        touched: Boolean = false,
    ): Answer<String> {
        while (true) {
            val (settled, wanted) =
                database.use {
                    val id = known(item)
                    look(item, id, plugin) to (id?.let { items(listOf(it)).singleOrNull() } ?: item)
                }
            if (settled != null) return settled
            if (Ability.SEARCH !in plugin.abilities) return missing
            val key = plugin.id to wanted.id.value
            val mine = Job()
            var other: Job? = null
            fun isFirst(): Boolean {
                other = searching.getAndUpdate { if (key in it) it else it + (key to mine) }[key]
                return other == null
            }
            try {
                // In the background, only once the script starts: a tap never waits for a queue.
                if (background || isFirst()) {
                    val answer = search(plugin, wanted, background) { !background || isFirst() }
                    if (other == null) {
                        if (answer is Answer.Failed) return answer
                        val found = choose(wanted, (answer as Answer.Ok).value.items)
                        return write(item, plugin, found, touched)
                    }
                }
            } finally {
                searching.update { if (it[key] === mine) it - key else it }
                mine.complete()
            }
            other?.join()
        }
    }

    private suspend fun search(
        plugin: Plugin,
        wanted: Item,
        background: Boolean,
        isWanted: () -> Boolean,
    ): Answer<ItemList> {
        val query = SearchQuery(wanted.title, setOf(wanted.kind), like = wanted)
        return runner.search(plugin, query, background, isWanted)
    }

    private suspend fun write(
        item: Item,
        plugin: Plugin,
        found: Choice,
        touched: Boolean,
    ): Answer<String> = database.use {
        val id = if (touched) keep(item) else known(item)
        // The user, or another search, may have been quicker.
        look(item, id, plugin) ?: remember(id, plugin, found)
    }

    /** Null when [plugin] must be asked. */
    private fun Tables.look(item: Item, id: ItemId?, plugin: Plugin): Answer<String>? {
        val written =
            id?.let { onlineQueries.sourceIn(it.value, plugin.id).executeAsOneOrNull() }
                ?: item.source?.takeIf { it.plugin == plugin.id }?.id
        if (written != null) return Answer.Ok(written)
        val last =
            id?.let { onlineQueries.unmatchedIn(it.value, plugin.id).executeAsOneOrNull() }
                ?: return null
        val isSettled =
            last.refused != 0L ||
                last.choices != null ||
                now() - last.checked_at_ms in 0 until NotFoundMs
        return if (isSettled) missing else null
    }

    private fun Tables.remember(id: ItemId?, plugin: Plugin, found: Choice): Answer<String> {
        // An answer of a plugin that was replaced since says nothing of the new one.
        val row =
            id?.value?.takeIf {
                onlineQueries.isCurrent(plugin.id, plugin.version.toLong()).executeAsOne()
            }
        if (found is Choice.Sure) {
            val place = checkNotNull(found.item.source).id
            if (row != null) {
                onlineQueries.addSource(plugin.id, place, row, "match")
                onlineQueries.settle(row, plugin.id)
            }
            return Answer.Ok(place)
        }
        if (row != null) {
            val choices = (found as? Choice.Doubtful)?.items?.map(::short)
            onlineQueries.putUnmatched(
                row,
                plugin.id,
                choices?.let { itemListJson(it).toString() },
                now(),
            )
        }
        return missing
    }

    /** Enough to choose. A plugin may give hundreds of creators. */
    private fun short(item: Item) = item.copy(creators = item.creators.take(20))
}
