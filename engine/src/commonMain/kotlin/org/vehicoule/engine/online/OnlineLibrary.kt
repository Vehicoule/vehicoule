package org.vehicoule.engine.online

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Question
import org.vehicoule.api.Source
import org.vehicoule.engine.Database
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.known
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.parseItemList

/** What `open` is for. The others are opened by looking inside. */
internal val playable = setOf(Kind.TRACK, Kind.FILM, Kind.EPISODE, Kind.BOOK, Kind.CHAPTER)

/** What is known without a plugin, and whether some of its files are here. */
internal data class Local(val details: Details, val hasFiles: Boolean)

/** What the library asks the plugins: the content of an item, and what only the user can tell. */
internal class OnlineLibrary(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val finder: Finder,
    scope: CoroutineScope,
) {
    val questions: StateFlow<List<Question>> = run {
        var changes = 0
        database
            .watch("unmatched", "plugin", "source", "file", "folder", "download") { ++changes }
            .map { ask() }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    private suspend fun ask(): List<Question> {
        val enabled = database.use { plugins.enabled(this) }.associateBy { it.id }
        fun canOpen(pluginId: String, item: Item): Boolean {
            val info = enabled[pluginId] ?: return false
            val ability = if (item.kind in playable) Ability.OPEN else Ability.DETAILS
            return item.universe in info.universes && ability in info.abilities
        }
        val rows = database.use { onlineQueries.doubtful().executeAsList() }.groupBy { it.item_id }
        return rows.keys.chunked(100).flatMap { ids ->
            val lost = database.use {
                val sources = onlineQueries.sourcesOf(ids).executeAsList().groupBy { it.item_id }
                items(ids.map(::ItemId)).filter { item ->
                    sources[item.id.value].orEmpty().none { canOpen(it.plugin_id, item) }
                }
            }
            lost.mapNotNull { item ->
                val choices =
                    rows.getValue(item.id.value).flatMap { row ->
                        if (!canOpen(row.plugin_id, item)) emptyList()
                        else {
                            val hosts = enabled.getValue(row.plugin_id).hosts
                            choices(row.choices.orEmpty(), Plugin(row.plugin_id, "", hosts))
                        }
                    }
                if (choices.isEmpty()) null else Question(item, choices)
            }
        }
    }

    /** "universe/plugin" of those that can play something. */
    fun openers(tables: Tables) = able(tables, Ability.OPEN)

    /** Of those that can say what is in an album. */
    fun describers(tables: Tables) = able(tables, Ability.DETAILS)

    private fun able(tables: Tables, ability: Ability): Set<String> =
        plugins
            .enabled(tables)
            .filter { ability in it.abilities }
            .flatMapTo(mutableSetOf()) { info ->
                info.universes.map { "${it.name.lowercase()}/${info.id}" }
            }

    private fun choices(json: String, plugin: Plugin): List<Item> = runCatching {
        parseItemList(Json.parseToJsonElement(json), plugin)
    }
        .getOrNull()
        ?.items
        .orEmpty()

    suspend fun answer(item: ItemId, choice: Item?): Unit = database.use {
        val id =
            item.value.takeIf { itemQueries.exists(it).executeAsOne() }
                ?: mergeQueries.mergedInto(item.value).executeAsOneOrNull()
                ?: return@use
        if (choice == null) {
            onlineQueries.refuse(id)
            return@use
        }
        val (plugin, place) = choice.source ?: return@use
        val pending = onlineQueries.unmatchedIn(id, plugin).executeAsOneOrNull()
        if (pending == null) {
            // A choice shown before reinstallation can still replace an automatic match.
            val sources = sourceQueries.of(id).executeAsList()
            if (sources.none { it.plugin_id == plugin && it.decided_by == "match" }) return@use
        } else {
            if (pending.refused != 0L) return@use
            val offered = choices(pending.choices ?: return@use, Plugin(plugin, "", emptyList()))
            if (offered.none { it.source == choice.source }) return@use
        }
        onlineQueries.forgetFound(id, plugin)
        onlineQueries.addSource(plugin, place, id, "user")
        onlineQueries.settle(id, plugin)
    }

    /** Keep the local identity even when another item shares this plugin source. */
    fun details(item: Item, local: Flow<Local>): Flow<Details> =
        combine(local, remote(item)) { (here, hasFiles), there ->
                when {
                    there == null -> here
                    there.loading || there.problem != null ->
                        here.copy(loading = there.loading, problem = there.problem)
                    else -> mergeDetails(here, hasFiles, there)
                }
            }
            .flowOn(Dispatchers.Default)

    /** What to bring to the device: the files that are here may be only a part of the album. */
    fun whole(item: Item, local: Flow<Local>): Flow<Details> =
        details(item, local.map { it.copy(hasFiles = false) })

    private fun mergeDetails(here: Details, localFiles: Boolean, there: Details): Details {
        val identity = here.item
        val remote =
            if (localFiles)
                identity.copy(
                    cover = identity.cover ?: there.item.cover,
                    creators = identity.creators.ifEmpty { there.item.creators },
                    year = identity.year ?: there.item.year,
                )
            else
                there.item.copy(
                    id = identity.id,
                    source = identity.source,
                    cover = there.item.cover ?: identity.cover,
                )
        val remoteContent = there.content.takeIf { it.items.isNotEmpty() || it.next != null }
        val content =
            if (localFiles && here.content.items.isNotEmpty()) here.content
            else remoteContent ?: here.content
        val rows =
            if (localFiles && here.rows.isNotEmpty()) here.rows
            else there.rows.ifEmpty { here.rows }
        return there.copy(
            item = remote,
            description =
                if (localFiles) here.description ?: there.description else there.description,
            content = content,
            rows = rows,
        )
    }

    private fun remote(item: Item): Flow<Details?> = flow {
        val places = database.use {
            val id = known(item)
            val sources = id?.let { sourceQueries.of(it.value).executeAsList() }.orEmpty()
            val plugins = sources.map { it.plugin_id } + listOfNotNull(item.source?.plugin)
            val hasContent = id != null && onlineQueries.hasContent(id.value).executeAsOne()
            plugins.takeIf { it.isNotEmpty() || item.kind in withContent && !hasContent }
        }
        if (places == null) {
            emit(null)
            return@flow
        }
        emit(Details(item, loading = true))
        val able = plugins.able(item.universe, Ability.DETAILS)
        val preferred = able.filter { it.id in places } + able.filter { it.id !in places }
        val result =
            finder.first(item, preferred) { plugin, id ->
                val asked = item.copy(source = Source(plugin.id, id))
                when (val answer = runner.details(plugin, asked)) {
                    is Answer.Failed -> answer
                    is Answer.Ok -> {
                        val given = answer.value.item
                        if (
                            given.source != asked.source ||
                                given.kind != item.kind ||
                                given.universe != item.universe
                        )
                            Answer.Failed(Problem.PLUGIN_FAILED)
                        else Answer.Ok(ours(answer.value, plugin))
                    }
                }
            }
        emit(
            when (result) {
                is Answer.Ok -> result.value
                is Answer.Failed -> Details(item, problem = result.problem)
            },
        )
    }

    private suspend fun ours(given: Details, plugin: Plugin): Details {
        val item = given.item
        val more =
            Ask(
                Ask.What.CONTENT,
                item.universe,
                kinds = setOf(item.kind),
                id = checkNotNull(item.source).id,
            )
        val content =
            given.content.items.filter { it.belongsTo(item.universe) && it.inside(item.kind) }
        return database.use {
            given.copy(
                item = inLibrary(listOf(item)).single(),
                content =
                    given.content.copy(
                        items = inLibrary(content),
                        next = more.next(plugin, given.content.next),
                    ),
                rows = rowsInLibrary(given.rows.inUniverse(item.universe)),
            )
        }
    }

    private val withContent =
        setOf(Kind.ALBUM, Kind.PLAYLIST, Kind.SERIES, Kind.SEASON, Kind.BOOK, Kind.PERSON)
}
