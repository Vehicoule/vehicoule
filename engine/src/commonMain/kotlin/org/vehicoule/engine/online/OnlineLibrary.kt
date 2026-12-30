package org.vehicoule.engine.online

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.PluginInfo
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
            .watch(
                "unmatched",
                "plugin",
                "plugin_version",
                "source",
                "file",
                "folder",
                "download",
            ) {
                ++changes
            }
            .map { ask() }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    private suspend fun ask(): List<Question> {
        val enabled = plugins.enabled()
        return database.use {
            onlineQueries
                .doubtful()
                .executeAsList()
                .groupBy { it.item_id }
                .mapNotNull { (id, rows) ->
                    val item = items(listOf(ItemId(id))).singleOrNull()
                    if (item == null || canOpen(item, enabled)) return@mapNotNull null
                    val choices = rows.flatMap { row ->
                        val hosts = enabled.find { it.id == row.plugin_id }?.hosts.orEmpty()
                        choices(row.choices.orEmpty(), Plugin(row.plugin_id, "", hosts))
                    }
                    if (choices.isEmpty()) null else Question(item, choices)
                }
        }
    }

    private fun Tables.canOpen(item: Item, enabled: List<PluginInfo>): Boolean {
        val ability = if (item.kind in playable) Ability.OPEN else Ability.DETAILS
        val able = enabled.filter { ability in it.abilities }.map { it.id }
        return sourceQueries.of(item.id.value).executeAsList().any { it.plugin_id in able } ||
            onlineQueries.opensHere(item.id.value).executeAsOne()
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
        onlineQueries.forgetFound(id, plugin)
        onlineQueries.addSource(plugin, place, id, "user")
        onlineQueries.settle(id, plugin)
    }

    /** [local] is what the device knows, now and later. */
    fun details(item: Item, local: Flow<Details>): Flow<Details> =
        combine(local, remote(item)) { here, there ->
            when (there) {
                Remote.NotAsked -> here
                Remote.Waiting -> here.copy(loading = true)
                is Remote.Failed -> here.copy(problem = there.problem)
                is Remote.Given ->
                    there.details.copy(
                        // The place of the item in the library never changes.
                        item =
                            there.details.item.copy(
                                id = here.item.id,
                                cover = there.details.item.cover ?: here.item.cover,
                            ),
                        content =
                            there.details.content.takeIf { it.items.isNotEmpty() } ?: here.content,
                        rows = there.details.rows.ifEmpty { here.rows },
                    )
            }
        }

    private sealed interface Remote {
        data object NotAsked : Remote

        data object Waiting : Remote

        data class Given(val details: Details) : Remote

        data class Failed(val problem: Problem) : Remote
    }

    private fun remote(item: Item): Flow<Remote> = flow {
        val (places, mustAsk) =
            database.use {
                val id = known(item)
                val places =
                    id?.let { sourceQueries.of(it.value).executeAsList() }
                        .orEmpty()
                        .associate { it.plugin_id to it.external_id } +
                        listOfNotNull(item.source).associate { it.plugin to it.id }
                val isUnknown = item.kind in withContent && (id == null || !hasContent(id))
                places.keys to (places.isNotEmpty() || isUnknown)
            }
        if (!mustAsk) {
            emit(Remote.NotAsked)
            return@flow
        }
        emit(Remote.Waiting)
        emit(ask(item, places))
    }

    private fun Tables.hasContent(id: ItemId) =
        onlineQueries.hasContent(id.value).executeAsOne() ||
            onlineQueries.hasFile(id.value).executeAsOne()

    private suspend fun ask(item: Item, places: Set<String>): Remote {
        val able = plugins.able(item.universe, Ability.DETAILS)
        var problem = Problem.NOT_FOUND
        // The others are only asked when none of its own is left.
        for (plugin in able.filter { it.id in places }.ifEmpty { able }) {
            val id =
                when (val found = finder.find(item, plugin)) {
                    is Answer.Ok -> found.value
                    is Answer.Failed -> {
                        if (found.problem != Problem.NOT_FOUND) problem = found.problem
                        continue
                    }
                }
            val asked = item.copy(source = Source(plugin.id, id))
            when (val answer = runner.details(plugin, asked)) {
                is Answer.Failed -> problem = answer.problem
                is Answer.Ok -> return Remote.Given(ours(answer.value, asked, plugin.id))
            }
        }
        return Remote.Failed(problem)
    }

    private suspend fun ours(given: Details, asked: Item, plugin: String): Details {
        val more = Ask(Ask.What.CONTENT, asked.universe, id = checkNotNull(asked.source).id)
        return database.use {
            given.copy(
                item =
                    inLibrary(listOf(given.item))
                        .single()
                        .copy(universe = asked.universe, kind = asked.kind, source = asked.source),
                content =
                    given.content.copy(
                        items =
                            inLibrary(
                                given.content.items.filter { it.universe == asked.universe },
                            ),
                        next =
                            more.copy(kinds = setOf(asked.kind)).next(plugin, given.content.next),
                    ),
                rows = rowsInLibrary(given.rows),
            )
        }
    }

    private companion object {
        val withContent =
            setOf(
                Kind.ALBUM,
                Kind.PLAYLIST,
                Kind.SERIES,
                Kind.SEASON,
                Kind.BOOK,
                Kind.PERSON,
            )
    }
}
