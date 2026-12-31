package org.vehicoule.engine.online

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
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
import org.vehicoule.engine.unlessFull

internal const val DayMs = 86_400_000L

/** How long "nothing was found" is believed. */
internal const val NotFoundMs = 30 * DayMs

/** Finds an item again in a plugin it does not come from, and remembers what came out of it. */
internal class Finder(
    private val database: Database,
    private val runner: PluginRunner,
    private val now: () -> Long,
) {
    private val missing = Answer.Ok(null)

    private class Search(val background: Boolean) {
        val result = CompletableDeferred<Answer<Choice>?>()
    }

    private data class Key(
        val plugin: String,
        val generation: String?,
        val item: ItemId,
        val unsaved: Item?,
    )

    private val searching = MutableStateFlow<Map<Key, Search>>(emptyMap())

    /** Opening, details and radio all skip doubtful matches and keep the last real failure. */
    suspend fun <T> first(
        item: Item,
        plugins: List<Plugin>,
        background: Boolean = false,
        touched: Boolean = false,
        get: suspend (Plugin, String) -> Answer<T>,
    ): Answer<T> {
        var problem = Problem.NOT_FOUND
        for (plugin in plugins) {
            val answer =
                runner.whileCurrent(plugin) {
                    when (val found = lookup(item, plugin, background, touched)) {
                        is Answer.Failed -> found
                        is Answer.Ok -> {
                            val id = found.value ?: return@whileCurrent null
                            val result = get(plugin, id)
                            // A choice shown earlier can replace a match during this very call.
                            val chosen = database.use { look(item, known(item), plugin) }
                            val current = (chosen as? Answer.Ok)?.value
                            if (current != null && current != id) get(plugin, current) else result
                        }
                    }
                }
            if (answer is Answer.Ok) return answer
            if (answer is Answer.Failed && answer.problem != Problem.NOT_FOUND)
                problem = answer.problem
        }
        return Answer.Failed(problem)
    }

    /** A successful miss is different from a plugin that fails every search. */
    suspend fun lookup(
        item: Item,
        plugin: Plugin,
        background: Boolean,
        touched: Boolean = false,
    ): Answer<String?> {
        var stalled: Search? = null
        while (runner.current(plugin)) {
            val mine = Search(background)
            var key: Key? = null
            var owner = mine
            var wanted = item
            try {
                val settled = database.use {
                    val id = known(item)
                    val known = look(item, id, plugin)
                    if (known != null) return@use known
                    if (Ability.SEARCH !in plugin.abilities) return@use missing
                    val k =
                        Key(plugin.id, plugin.generation, id ?: item.id, item.takeIf { id == null })
                    key = k
                    owner =
                        searching
                            .updateAndGet {
                                if (it[k] == null || it[k] === stalled) it + (k to mine) else it
                            }
                            .getValue(k)
                    if (owner === mine && id != null && (touched || !background))
                        wanted = items(listOf(id)).singleOrNull() ?: item
                    null
                }
                if (settled != null) return settled
                val k = checkNotNull(key)
                val result =
                    if (owner !== mine && owner.background && !background) {
                        // Share a quick answer. Reclaim a stalled search within the tap budget.
                        withTimeoutOrNull(100) { owner.result.await() }
                            ?: run {
                                stalled = owner
                                continue
                            }
                    } else if (owner !== mine) owner.result.await() ?: continue
                    else {
                        val query = SearchQuery(wanted.title, setOf(wanted.kind), like = wanted)
                        val answer =
                            runner.search(plugin, query, background) { searching.value[k] === mine }
                        if (searching.value[k] !== mine) continue
                        when (answer) {
                            is Answer.Failed -> answer
                            is Answer.Ok -> Answer.Ok(choose(wanted, answer.value.items))
                        }
                    }
                mine.result.complete(result)
                if (result is Answer.Failed) return result
                // What was found is still good when it cannot be remembered.
                val found = (result as Answer.Ok).value
                return unlessFull {
                    database.use {
                        if (!runner.current(plugin)) return@use missing
                        if (owner === mine && searching.value[k] !== mine) return@use missing
                        val id = known(item) ?: if (touched) keep(item) else null
                        if ((id ?: item.id) != k.item) return@use missing
                        look(item, id, plugin) ?: remember(id, plugin, found)
                    }
                } ?: Answer.Ok(found.place())
            } finally {
                key?.let { k -> searching.update { if (it[k] === mine) it - k else it } }
                // A cancelled owner leaves the next caller free to search.
                mine.result.complete(null)
            }
        }
        return missing
    }

    /** Null when [plugin] must be asked. */
    private fun Tables.look(item: Item, id: ItemId?, plugin: Plugin): Answer<String?>? {
        val written =
            id?.let { onlineQueries.sourceIn(it.value, plugin.id).executeAsOneOrNull() }
                ?: item.source?.takeIf { id == null && it.plugin == plugin.id }?.id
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

    private fun Tables.remember(id: ItemId?, plugin: Plugin, found: Choice): Answer<String?> {
        val row = id?.value
        val place = found.place()
        if (place != null) {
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

    private fun Choice.place() = (this as? Choice.Sure)?.let { checkNotNull(it.item.source).id }

    /** Enough to choose. A plugin may give hundreds of creators. */
    private fun short(item: Item) = item.copy(creators = item.creators.take(20))
}
