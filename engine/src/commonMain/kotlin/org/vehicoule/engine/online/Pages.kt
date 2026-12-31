package org.vehicoule.engine.online

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.plugins.At
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.pageJson
import org.vehicoule.engine.plugins.parsePage
import org.vehicoule.engine.unlessFull

private const val FreshMs = 10 * 60_000L

/** The home, the explore page and the categories of the plugins, kept for a short while. */
internal class Pages(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val locale: () -> Locale,
    private val now: () -> Long,
) {
    /** What one plugin gives of the page: maybe an old one, then the new one or a problem. */
    private class Part(
        val plugin: Plugin,
        val page: Page? = null,
        val problem: Problem? = null,
        val loading: Boolean = false,
    )

    fun page(place: Place): Flow<Page> = channelFlow {
        val ask = ask(place)
        val able = able(ask).filter { place !is Place.Inside || it.id == place.source.plugin }
        if (place is Place.Inside && able.isEmpty()) {
            send(
                Page(
                    problems = listOf(PluginProblem(place.source.plugin, Problem.UNAVAILABLE)),
                ),
            )
            return@channelFlow
        }
        val key = key(ask)
        val parts = able.mapTo(mutableListOf()) { kept(it, key, ask.universe) }
        val oneAtATime = Mutex()
        suspend fun report() = send(whole(ask, parts))
        report()
        parts.toList().forEachIndexed { i, old ->
            if (old.loading)
                launch {
                    val part = browse(old.plugin, ask, null, old.page)
                    if (part.problem == null && key == key(ask))
                        part.page?.let { keep(old.plugin, key, it) }
                    oneAtATime.withLock {
                        parts[i] = part
                        report()
                    }
                }
        }
    }
        .flowOn(Dispatchers.Default)

    suspend fun more(next: Next): Answer<Page> =
        withContext(Dispatchers.Default) {
            val notFound = Answer.Failed(Problem.NOT_FOUND)
            val ask = Ask.read(next)?.takeIf { it.what in pages } ?: return@withContext notFound
            val rest = ask.rest.associateBy { it.plugin }
            val active = able(ask).filter { rest[it.id]?.belongsTo(it) == true }
            val parts = coroutineScope {
                active.map { async { browse(it, ask, Next(rest.getValue(it.id).next)) } }.awaitAll()
            }
            if (parts.all { it.page == null })
                return@withContext failure(parts.mapNotNull { it.problem })
            Answer.Ok(whole(ask, parts))
        }

    private suspend fun able(ask: Ask) = plugins.able(ask.universe, Ability.BROWSE)

    private suspend fun browse(plugin: Plugin, ask: Ask, next: Next?, stale: Page? = null): Part {
        val at =
            when (ask.what) {
                Ask.What.EXPLORE -> At.Explore
                Ask.What.INSIDE -> At.Inside(ask.id)
                else -> At.Home
            }
        val answer =
            runner.whileCurrent(plugin) { runner.browse(plugin, at, ask.universe, next) }
                ?: return Part(plugin)
        return when (answer) {
            is Answer.Failed -> Part(plugin, stale, answer.problem)
            is Answer.Ok -> {
                val page = answer.value
                val empty = page.rows.isEmpty() && page.categories.isEmpty()
                val filtered =
                    page.copy(
                        rows = page.rows.inUniverse(ask.universe),
                        next = after(next, page.next, empty),
                    )
                Part(plugin, filtered)
            }
        }
    }

    private suspend fun whole(ask: Ask, parts: List<Part>): Page {
        val pages = parts.mapNotNull { it.page }
        val rest = parts.mapNotNull { part ->
            part.page?.next?.let { Ask.Rest(part.plugin, it) }
                ?: if (part.problem != null) ask.rest.find { it.belongsTo(part.plugin) } else null
        }
        val rows = pages.flatMap { it.rows }
        val problems = parts.mapNotNull { part ->
            part.problem?.let { PluginProblem(part.plugin.id, it) }
        }
        return Page(
            rows = database.use { rowsInLibrary(rows) },
            categories = pages.flatMap { it.categories },
            next = ask.next(rest),
            loading = parts.any { it.loading },
            problems = problems,
        )
    }

    private suspend fun kept(plugin: Plugin, key: String, universe: Universe): Part {
        val row = database.use { onlineQueries.pageOf(plugin.id, key).executeAsOneOrNull() }
        val page = row?.let {
            runCatching {
                parsePage(Json.parseToJsonElement(it.content), plugin, universe)
            }
                .getOrNull()
        }
        // The clock of the device may have been moved back.
        val isFresh = row != null && page != null && row.expires_at_ms - now() in 1..FreshMs
        return Part(plugin, page, loading = !isFresh)
    }

    private suspend fun keep(plugin: Plugin, key: String, page: Page) {
        // Cursors and category IDs may themselves be file addresses.
        if ("://" in key || "://" in page.next?.value.orEmpty()) return
        if (page.categories.any { "://" in it.place.source.id }) return
        if (page.rows.any { "://" in (it.more as? Place.Inside)?.source?.id.orEmpty() }) return
        val content = pageJson(page).toString()
        unlessFull {
            database.use {
                // The page of a plugin that was replaced since is not the page of the new one.
                if (runner.current(plugin)) {
                    onlineQueries.forgetOldPages(now() - NotFoundMs)
                    onlineQueries.putPage(plugin.id, key, content, now() + FreshMs)
                }
            }
        }
    }

    private fun ask(place: Place) =
        when (place) {
            is Place.Home -> Ask(Ask.What.HOME, place.universe)
            is Place.Explore -> Ask(Ask.What.EXPLORE, place.universe)
            is Place.Inside -> Ask(Ask.What.INSIDE, place.universe, id = place.source.id)
        }

    private fun key(ask: Ask): String {
        val (language, region) = locale()
        return "${ask.what} ${ask.universe} $language-$region ${ask.id}"
    }

    private companion object {
        val pages = setOf(Ask.What.HOME, Ask.What.EXPLORE, Ask.What.INSIDE)
    }
}
