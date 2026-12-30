package org.vehicoule.engine.online

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
            send(Page(problems = listOf(PluginProblem(place.source.plugin, Problem.UNAVAILABLE))))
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
                    val answer = browse(old.plugin, ask, next = null)
                    if (answer is Answer.Ok) keep(old.plugin, key, answer.value)
                    oneAtATime.withLock {
                        parts[i] =
                            when (answer) {
                                is Answer.Ok -> Part(old.plugin, answer.value)
                                is Answer.Failed -> Part(old.plugin, old.page, answer.problem)
                            }
                        report()
                    }
                }
        }
    }

    suspend fun more(next: Next): Answer<Page> {
        val notFound = Answer.Failed(Problem.NOT_FOUND)
        val ask = Ask.read(next)?.takeIf { it.what in pages } ?: return notFound
        val rest = ask.rest.associateBy { it.plugin }
        val parts = coroutineScope {
            able(ask)
                .filter { it.id in rest }
                .map { plugin ->
                    async {
                        when (
                            val answer = browse(plugin, ask, Next(rest.getValue(plugin.id).next))
                        ) {
                            is Answer.Ok -> Part(plugin, answer.value)
                            is Answer.Failed -> Part(plugin, problem = answer.problem)
                        }
                    }
                }
                .awaitAll()
        }
        if (parts.all { it.page == null })
            return parts.firstNotNullOfOrNull { it.problem }?.let { Answer.Failed(it) } ?: notFound
        val page = whole(ask, parts)
        // One that failed is asked the same thing again next time.
        val again = parts.mapNotNull { if (it.page == null) rest[it.plugin.id] else restOf(it) }
        return Answer.Ok(page.copy(next = ask.next(again)))
    }

    private suspend fun able(ask: Ask) = plugins.able(ask.universe, Ability.BROWSE)

    private suspend fun browse(plugin: Plugin, ask: Ask, next: Next?): Answer<Page> {
        val at =
            when (ask.what) {
                Ask.What.EXPLORE -> At.Explore
                Ask.What.INSIDE -> At.Inside(ask.id)
                else -> At.Home
            }
        return when (val answer = runner.browse(plugin, at, ask.universe, next)) {
            is Answer.Failed -> answer
            is Answer.Ok -> {
                val page = answer.value
                // A plugin may ignore what it was asked.
                val rows =
                    page.rows.mapNotNull { row ->
                        val items = row.items.filter { it.universe == ask.universe }
                        row.copy(items = items).takeIf { items.isNotEmpty() || row.items.isEmpty() }
                    }
                Answer.Ok(Page(rows, page.categories, after(next, page.next, page.rows.isEmpty())))
            }
        }
    }

    /** In the order of the plugins. The items are looked up now: the library may have changed. */
    private suspend fun whole(ask: Ask, parts: List<Part>): Page {
        val given = parts.mapNotNull { it.page }
        return database.use {
            inLibrary(
                Page(
                    rows = given.flatMap { it.rows },
                    categories = given.flatMap { it.categories },
                    next = ask.next(parts.mapNotNull(::restOf)),
                    loading = parts.any { it.loading },
                    problems =
                        parts.mapNotNull { part ->
                            part.problem?.let { PluginProblem(part.plugin.id, it) }
                        },
                ),
            )
        }
    }

    private fun restOf(part: Part) = part.page?.next?.let { Ask.Rest(part.plugin.id, it.value) }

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

    private suspend fun keep(plugin: Plugin, key: String, page: Page) = database.use {
        // The page of a plugin that was replaced since is not the page of the new one.
        if (onlineQueries.isCurrent(plugin.id, plugin.version.toLong()).executeAsOne()) {
            onlineQueries.forgetOldPages(now() - NotFoundMs)
            onlineQueries.putPage(plugin.id, key, pageJson(page).toString(), now() + FreshMs)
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
