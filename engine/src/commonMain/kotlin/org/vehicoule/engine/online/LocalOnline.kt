package org.vehicoule.engine.online

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.SearchQuery

/** Only a plain search so far. Block 5 merges the same items, pages through and does the rest. */
internal class LocalOnline(
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
) : Online {
    override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> =
        channelFlow {
            val able = plugins.able(universe, Ability.SEARCH)
            val answers = arrayOfNulls<Answer<ItemList>>(able.size)
            val oneAtATime = Mutex()
            suspend fun report() = send(found(able.map { it.id }, answers.toList()))
            report()
            able.forEachIndexed { i, plugin ->
                launch {
                    val answer = runner.search(plugin, SearchQuery(text, kinds))
                    oneAtATime.withLock {
                        answers[i] = answer
                        report()
                    }
                }
            }
        }

    private fun found(plugins: List<String>, answers: List<Answer<ItemList>?>) =
        Found(
            ItemList(answers.filterIsInstance<Answer.Ok<ItemList>>().flatMap { it.value.items }),
            loading = null in answers,
            problems =
                plugins.zip(answers).mapNotNull { (plugin, answer) ->
                    (answer as? Answer.Failed)?.let { PluginProblem(plugin, it.problem) }
                },
        )

    override fun page(place: Place): Flow<Page> = flowOf(Page())

    override suspend fun more(next: Next): Answer<ItemList> = Answer.Ok(ItemList(emptyList()))

    override suspend fun morePage(next: Next): Answer<Page> = Answer.Ok(Page())

    override suspend fun lyrics(item: Item): Answer<Lyrics> = Answer.Failed(Problem.NOT_FOUND)
}
