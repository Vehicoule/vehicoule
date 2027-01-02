package org.vehicoule.engine.online

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.LyricsVersion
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
    override val connected: StateFlow<Boolean>,
) : Online {
    override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> =
        channelFlow {
            val able = plugins.able(universe, Ability.SEARCH)
            val ask = Ask(Ask.What.SEARCH, universe, text = text, kinds = kinds)
            val answers = arrayOfNulls<Answer<Results>>(able.size)
            val loading = BooleanArray(able.size) { true }
            val oneAtATime = Mutex()
            suspend fun report() = send(found(ask, able, answers.toList(), loading.any { it }))
            report()
            able.forEachIndexed { i, plugin ->
                launch {
                    val answer = search(plugin, ask, next = null)
                    oneAtATime.withLock {
                        answers[i] = answer
                        loading[i] = false
                        report()
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)

    /** What one plugin found, read once for all the comparisons that follow. */
    private class Results(val items: List<Described>, val rest: Ask.Rest?)

    private suspend fun search(plugin: Plugin, ask: Ask, next: Next?): Answer<Results>? {
        val query = SearchQuery(ask.text, ask.kinds, next = next)
        val answer = runner.whileCurrent(plugin) { runner.search(plugin, query) } ?: return null
        return when (answer) {
            is Answer.Failed -> answer
            is Answer.Ok -> {
                val list = answer.value
                val asked =
                    list.items.filter {
                        it.belongsTo(ask.universe) && (ask.kinds.isEmpty() || it.kind in ask.kinds)
                    }
                val items = database.use { inLibrary(asked) }.map(::Described)
                val more = after(next, list.next, list.items.isEmpty())
                Answer.Ok(Results(items, more?.let { Ask.Rest(plugin, it) }))
            }
        }
    }

    private fun found(
        ask: Ask,
        able: List<Plugin>,
        answers: List<Answer<Results>?>,
        loading: Boolean = false,
    ): Found {
        val given = answers.filterIsInstance<Answer.Ok<Results>>().map { it.value }
        val rest =
            able.zip(answers).mapNotNull { (plugin, answer) ->
                when (answer) {
                    is Answer.Ok -> answer.value.rest
                    is Answer.Failed -> ask.rest.find { it.belongsTo(plugin) }
                    null -> null
                }
            }
        return Found(
            ItemList(joined(given.map { it.items }), ask.next(rest)),
            loading = loading,
            problems =
                able.zip(answers).mapNotNull { (plugin, answer) ->
                    (answer as? Answer.Failed)?.let { PluginProblem(plugin.id, it.problem) }
                },
        )
    }

    override fun page(place: Place): Flow<Page> = pages.page(place)

    override suspend fun morePage(next: Next): Answer<Page> = pages.more(next)

    override suspend fun lyrics(item: Item): Answer<Lyrics> = lyrics.of(item)

    suspend fun lyrics(item: Item, background: Boolean): Answer<Lyrics> =
        lyrics.of(item, background)

    override suspend fun lyricsVersions(item: Item) = lyrics.versions(item)

    override suspend fun chooseLyrics(item: Item, version: LyricsVersion) =
        lyrics.choose(item, version)

    override suspend fun readLyrics(item: Item, file: ByteArray) = lyrics.read(item, file)

    override suspend fun moveLyrics(item: Item, laterMs: Long) = lyrics.move(item, laterMs)

    override suspend fun more(next: Next): Answer<ItemList> =
        withContext(Dispatchers.Default) {
            val ask = Ask.read(next) ?: return@withContext notFound
            val ability =
                when (ask.what) {
                    Ask.What.SEARCH -> return@withContext moreResults(ask)
                    Ask.What.CONTENT -> Ability.DETAILS
                    Ask.What.RADIO -> Ability.RADIO
                    else -> return@withContext notFound
                }
            val rest = ask.rest.singleOrNull() ?: return@withContext notFound
            val kind = ask.kinds.singleOrNull() ?: return@withContext notFound
            val plugin =
                plugins.able(ask.universe, ability).find(rest::belongsTo)
                    ?: return@withContext notFound
            val from = Next(rest.next)
            if (ability == Ability.RADIO) return@withContext radio(ask, plugin, from)
            val item = Item(ItemId(""), ask.universe, kind, "", source = Source(plugin.id, ask.id))
            val answer =
                runner.whileCurrent(plugin) { runner.details(plugin, item, from) }
                    ?: return@withContext notFound
            when (answer) {
                is Answer.Failed -> answer
                is Answer.Ok -> Answer.Ok(ours(answer.value.content, ask, plugin, from))
            }
        }

    private suspend fun moreResults(ask: Ask): Answer<ItemList> {
        val rest = ask.rest.associateBy { it.plugin }
        val able =
            plugins.able(ask.universe, Ability.SEARCH).filter { rest[it.id]?.belongsTo(it) == true }
        val answers = coroutineScope {
            able.map { async { search(it, ask, Next(rest.getValue(it.id).next)) } }.awaitAll()
        }
        val result = found(ask, able, answers)
        if (answers.none { it is Answer.Ok }) return failure(result.problems.map { it.problem })
        return Answer.Ok(result.list)
    }

    private suspend fun ours(list: ItemList, ask: Ask, plugin: Plugin, from: Next?): ItemList {
        val more = after(from, list.next, list.items.isEmpty())
        val asked =
            list.items.filter {
                it.belongsTo(ask.universe) &&
                    (if (ask.what == Ask.What.RADIO) it.kind in playable
                    else it.inside(ask.kinds.single()))
            }
        return ItemList(database.use { inLibrary(asked) }, ask.next(plugin, more))
    }

    /** What goes well after [seed]: from the first plugin that has it and has an idea. */
    suspend fun radio(seed: Item?, next: Next?): Answer<ItemList> {
        if (next != null) return more(next)
        if (seed == null) return notFound
        return finder.first(seed, plugins.able(seed.universe, Ability.RADIO)) { plugin, id ->
            val ask = Ask(Ask.What.RADIO, seed.universe, kinds = setOf(seed.kind), id = id)
            radio(ask, plugin, null)
        }
    }

    private suspend fun radio(ask: Ask, plugin: Plugin, from: Next?): Answer<ItemList> {
        val answer =
            runner.whileCurrent(plugin) { runner.radio(plugin, ask.id, ask.kinds.single(), from) }
                ?: return notFound
        return when (answer) {
            is Answer.Failed -> answer
            is Answer.Ok -> {
                val list = ours(answer.value, ask, plugin, from)
                if (from == null && list.items.isEmpty()) notFound else Answer.Ok(list)
            }
        }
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
            fun same(other: Described) = compare(other, one) == Match.SURE
            // Two people may have the same name: a name that somebody says twice proves nothing.
            if (one.item.kind != Kind.PERSON) before.any(::same)
            else before.count(::same) == 1 && list.count(::same) == 1
        }
    }
    return kept.map { it.item }.distinctBy { it.id }
}

internal fun failure(problems: List<Problem>) =
    Answer.Failed(problems.lastOrNull { it != Problem.NOT_FOUND } ?: Problem.NOT_FOUND)
