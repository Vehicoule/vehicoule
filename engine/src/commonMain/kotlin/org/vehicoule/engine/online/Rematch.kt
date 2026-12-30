package org.vehicoule.engine.online

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
        var reconnecting = false
        val isOnline = connection.map { it != Connection.NONE }.distinctUntilChanged()
        combine(plugins.openers(), isOnline, ::Pair).collectLatest { (_, online) ->
            if (!online) {
                reconnecting = true
                return@collectLatest
            }
            if (reconnecting) delay(1_000)
            reconnecting = false
            val failures = mutableMapOf<String, Int>()
            for (universe in Universe.entries) findAll(universe, failures)
        }
    }

    private suspend fun findAll(universe: Universe, failures: MutableMap<String, Int>) {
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
        for (batch in lost.chunked(100)) {
            val items = database.use { items(batch.map(::ItemId)) }
            for (item in items) {
                if (searchers.all { (failures[it.id] ?: 0) >= MaxFailures }) return
                plugins@ for (plugin in searchers) {
                    var count = failures[plugin.id] ?: 0
                    while (count < MaxFailures) {
                        runner.awaitReady(plugin.id)
                        if (connection.value == Connection.NONE) return
                        when (val answer = finder.lookup(item, plugin, background = true)) {
                            is Answer.Ok -> {
                                failures.remove(plugin.id)
                                if (answer.value != null) break@plugins
                                break
                            }
                            is Answer.Failed -> {
                                failures[plugin.id] = ++count
                                if (answer.problem != Problem.TOO_MANY_REQUESTS) break
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val MaxFailures = 3
    }
}
