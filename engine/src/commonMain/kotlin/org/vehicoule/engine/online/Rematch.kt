package org.vehicoule.engine.online

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.items
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner

/**
 * After a change of plugins, finds again what the user has and that nothing opens any more. One
 * item at a time, behind everything the user asks.
 */
internal class Rematch(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val finder: Finder,
    private val connection: StateFlow<Connection>,
    private val now: () -> Long,
) {
    /** Once now, then after each change of a plugin. A change starts it over, offline stops it. */
    fun start(scope: CoroutineScope) = scope.launch {
        var changes = 0
        val isOnline = connection.map { it != Connection.NONE }.distinctUntilChanged()
        combine(database.watch("plugin", "plugin_version") { ++changes }, isOnline, ::Pair)
            .collectLatest { (_, online) ->
                if (online) for (universe in Universe.entries) findAll(universe)
            }
    }

    private suspend fun findAll(universe: Universe) {
        val openers = plugins.able(universe, Ability.OPEN)
        val searchers = openers.filter { Ability.SEARCH in it.abilities }
        if (searchers.isEmpty()) return
        val lost = database.use {
            onlineQueries
                .lost(
                    universe.name.lowercase(),
                    openers.map { it.id },
                    searchers.map { it.id },
                    now() - NotFoundMs,
                    searchers.size.toLong(),
                )
                .executeAsList()
        }
        val failures = HashMap<String, Int>()
        for (id in lost) {
            val item = database.use { items(listOf(ItemId(id))) }.singleOrNull() ?: continue
            for (plugin in searchers) {
                // One that only fails is left alone until the next change.
                if ((failures[plugin.id] ?: 0) >= MaxFailures) continue
                val found = findPatiently(plugin) { finder.find(item, it, background = true) }
                if (found is Answer.Ok) {
                    failures -= plugin.id
                    break
                }
                if ((found as Answer.Failed).problem == Problem.NOT_FOUND) failures -= plugin.id
                else failures[plugin.id] = (failures[plugin.id] ?: 0) + 1
            }
        }
    }

    /** Waits when [plugin] asks to slow down, then asks again. */
    private suspend fun findPatiently(
        plugin: Plugin,
        find: suspend (Plugin) -> Answer<String>,
    ): Answer<String> {
        repeat(MaxFailures) {
            runner.awaitReady(plugin.id)
            val found = find(plugin)
            if (found != Answer.Failed(Problem.TOO_MANY_REQUESTS)) return found
        }
        return Answer.Failed(Problem.TOO_MANY_REQUESTS)
    }

    private companion object {
        const val MaxFailures = 3
    }
}
