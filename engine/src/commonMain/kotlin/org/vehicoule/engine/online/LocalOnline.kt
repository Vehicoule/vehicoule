package org.vehicoule.engine.online

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.Described
import org.vehicoule.engine.Match
import org.vehicoule.engine.compare
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.SearchQuery

/** Asks every plugin that can, and makes one answer of theirs. */
internal class LocalOnline(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val finder: Finder,
    private val pages: Pages,
    private val lyrics: SongLyrics,
) : Online {
    override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> =
        channelFlow {
            val able = plugins.able(universe, Ability.SEARCH)
            val ask = Ask(Ask.What.SEARCH, universe, text = text, kinds = kinds)
            val answers = arrayOfNulls<Answer<Results>>(able.size)
            val oneAtATime = Mutex()
            suspend fun report() = send(found(ask, able, answers.toList()))
            report()
            able.forEachIndexed { i, plugin ->
                launch {
                    val answer = search(plugin, ask, next = null)
                    oneAtATime.withLock {
                        answers[i] = answer
                        report()
                    }
                }
            }
        }

    /** What one plugin found, read once for all the comparisons that follow. */
    private class Results(val items: List<Described>, val rest: Ask.Rest?)

    private suspend fun search(plugin: Plugin, ask: Ask, next: Next?): Answer<Results> =
        when (
            val answer =
                runner.search(plugin, SearchQuery(ask.text, ask.kinds, like = null, next = next))
        ) {
            is Answer.Failed -> answer
            is Answer.Ok -> {
                // A plugin may ignore what it was asked.
                val asked =
                    answer.value.items.filter {
                        it.universe == ask.universe && (ask.kinds.isEmpty() || it.kind in ask.kinds)
                    }
                val items = database.use { inLibrary(asked) }
                val more = after(next, answer.value.next, answer.value.items.isEmpty())
                Answer.Ok(
                    Results(items.map(::Described), more?.let { Ask.Rest(plugin.id, it.value) }),
                )
            }
        }

    private fun found(ask: Ask, able: List<Plugin>, answers: List<Answer<Results>?>): Found {
        val given = answers.filterIsInstance<Answer.Ok<Results>>().map { it.value }
        return Found(
            ItemList(joined(given.map { it.items }), ask.next(given.mapNotNull { it.rest })),
            loading = null in answers,
            problems =
                able.zip(answers).mapNotNull { (plugin, answer) ->
                    (answer as? Answer.Failed)?.let { PluginProblem(plugin.id, it.problem) }
                },
        )
    }

    override fun page(place: Place): Flow<Page> = pages.page(place)

    override suspend fun morePage(next: Next): Answer<Page> = pages.more(next)

    override suspend fun lyrics(item: Item): Answer<Lyrics> = lyrics.of(item)

    override suspend fun more(next: Next): Answer<ItemList> {
        val ask = Ask.read(next) ?: return notFound
        return when (ask.what) {
            Ask.What.SEARCH -> moreResults(ask)
            Ask.What.CONTENT ->
                moreOfOne(ask, Ability.DETAILS) { plugin, kind, from ->
                    val asked =
                        Item(ItemId(""), ask.universe, kind, "", source = Source(plugin.id, ask.id))
                    when (val answer = runner.details(plugin, asked, from)) {
                        is Answer.Failed -> answer
                        is Answer.Ok -> Answer.Ok(answer.value.content)
                    }
                }
            Ask.What.RADIO ->
                moreOfOne(ask, Ability.RADIO) { plugin, kind, from ->
                    runner.radio(plugin, ask.id, kind, from)
                }
            Ask.What.HOME,
            Ask.What.EXPLORE,
            Ask.What.INSIDE -> notFound
        }
    }

    private suspend fun moreResults(ask: Ask): Answer<ItemList> {
        val rest = ask.rest.associateBy { it.plugin }
        val able = plugins.able(ask.universe, Ability.SEARCH).filter { it.id in rest }
        val answers = coroutineScope {
            able.map { async { search(it, ask, Next(rest.getValue(it.id).next)) } }.awaitAll()
        }
        if (answers.none { it is Answer.Ok })
            return answers.firstOrNull() as? Answer.Failed ?: notFound
        val found = found(ask, able, answers)
        // One that failed is asked the same thing again next time.
        val again =
            able.zip(answers).mapNotNull { (plugin, answer) ->
                when (answer) {
                    is Answer.Ok -> answer.value.rest
                    is Answer.Failed -> rest[plugin.id]
                }
            }
        return Answer.Ok(found.list.copy(next = ask.next(again)))
    }

    private suspend fun moreOfOne(
        ask: Ask,
        ability: Ability,
        get: suspend (Plugin, Kind, Next) -> Answer<ItemList>,
    ): Answer<ItemList> {
        val rest = ask.rest.singleOrNull() ?: return notFound
        val kind = ask.kinds.singleOrNull() ?: return notFound
        val plugin =
            plugins.able(ask.universe, ability).find { it.id == rest.plugin } ?: return notFound
        return when (val answer = get(plugin, kind, Next(rest.next))) {
            is Answer.Failed -> answer
            is Answer.Ok -> Answer.Ok(ours(answer.value, ask, plugin, Next(rest.next)))
        }
    }

    private suspend fun ours(list: ItemList, ask: Ask, plugin: Plugin, from: Next?): ItemList {
        val more = after(from, list.next, list.items.isEmpty())
        val asked =
            list.items.filter {
                it.universe == ask.universe && (ask.what != Ask.What.RADIO || it.kind in playable)
            }
        return ItemList(database.use { inLibrary(asked) }, ask.next(plugin.id, more))
    }

    /** What goes well after [seed]: from the first plugin that has it and has an idea. */
    suspend fun radio(seed: Item?, next: Next?): Answer<ItemList> {
        if (next != null) return more(next)
        if (seed == null) return notFound
        var problem = Problem.NOT_FOUND
        for (plugin in plugins.able(seed.universe, Ability.RADIO)) {
            val answer =
                when (val found = finder.find(seed, plugin)) {
                    is Answer.Failed -> found
                    is Answer.Ok -> {
                        val ask =
                            Ask(
                                Ask.What.RADIO,
                                seed.universe,
                                kinds = setOf(seed.kind),
                                id = found.value,
                            )
                        when (val list = runner.radio(plugin, found.value, seed.kind)) {
                            is Answer.Failed -> list
                            is Answer.Ok -> Answer.Ok(ours(list.value, ask, plugin, from = null))
                        }
                    }
                }
            if (answer is Answer.Ok && answer.value.items.isNotEmpty()) return answer
            if (answer is Answer.Failed && answer.problem != Problem.NOT_FOUND)
                problem = answer.problem
        }
        return Answer.Failed(problem)
    }

    private val notFound = Answer.Failed(Problem.NOT_FOUND)
}

/** Null at the end, and when a plugin turns in circles: its list would never end. */
internal fun after(asked: Next?, given: Next?, isEmpty: Boolean): Next? = given.takeIf {
    it != asked && !isEmpty
}

/**
 * The lists of several plugins, one after the other. What is surely in one before is left out, and
 * what one plugin says twice stays twice.
 */
internal fun joined(lists: List<List<Described>>): List<Item> {
    val kept = mutableListOf<Described>()
    for (list in lists) {
        val before = kept.toList()
        kept += list.filterNot { one ->
            val same = before.filter { compare(it, one) == Match.SURE }
            // Two people may have the same name: a name that somebody says twice proves nothing.
            if (one.item.kind != Kind.PERSON) same.isNotEmpty()
            else same.size == 1 && list.count { compare(it, one) == Match.SURE } == 1
        }
    }
    return kept.map { it.item }.distinctBy { it.id }
}
