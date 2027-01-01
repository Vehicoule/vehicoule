package org.vehicoule.app.demo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Available
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.PluginInfo
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

/** Two are there already when it gets [samples], and two more can be added. */
internal class DemoPlugins(samples: Boolean) : Plugins {
    private val address = "https://plugins.example/catalogue.json"
    private val songs =
        plugin(
            "songs",
            "Songs",
            listOf("songs.example"),
            "Free music",
            Ability.SEARCH,
            Ability.OPEN,
        )
    private val words = plugin("words", "Words", listOf("words.example"), null, Ability.LYRICS)
    private val offered =
        listOf(
            plugin("waves", "Waves", listOf("waves.example"), "Radios of the world", Ability.RADIO),
            plugin("charts", "Charts", emptyList(), null, Ability.BROWSE),
        )

    var asked = 0
        private set

    override val installed =
        MutableStateFlow(
            if (!samples) emptyList()
            else
                listOf(
                    InstalledPlugin(songs, enabled = true, catalogue = address, previous = 2),
                    InstalledPlugin(
                        words,
                        enabled = true,
                        update =
                            AvailablePlugin(
                                words.copy(version = 4, hosts = words.hosts + "more.example"),
                                address,
                            ),
                        catalogue = address,
                    ),
                ),
        )
    override val catalogues =
        MutableStateFlow(
            if (samples) listOf(Catalogue(address, "Catalogue", ours = true)) else emptyList(),
        )
    override val abilities =
        MutableStateFlow(Universe.entries.associateWith { Ability.entries.toSet() })

    private fun plugin(
        id: String,
        name: String,
        hosts: List<String>,
        description: String?,
        vararg abilities: Ability,
    ) = PluginInfo(id, name, 3, setOf(Universe.MUSIC), abilities.toSet(), hosts, description)

    private fun change(id: String, what: (InstalledPlugin) -> InstalledPlugin?): Answer<Unit> {
        installed.update { all -> all.mapNotNull { if (it.info.id == id) what(it) else it } }
        return Answer.Ok(Unit)
    }

    override suspend fun addCatalogue(url: String): Answer<Catalogue> {
        if (!url.startsWith("https://")) return Answer.Failed(Problem.NOT_FOUND)
        val added = Catalogue(url, url.substringAfter("//"), ours = false)
        catalogues.update { it + added }
        return Answer.Ok(added)
    }

    override suspend fun removeCatalogue(url: String): Answer<Unit> {
        catalogues.update { all -> all.filter { it.url != url } }
        return Answer.Ok(Unit)
    }

    override suspend fun available(): Available {
        asked++
        delay(WAIT)
        if (catalogues.value.isEmpty()) return Available(emptyList())
        return Available(offered.map { AvailablePlugin(it, address, it.id == "charts") })
    }

    override suspend fun install(plugin: AvailablePlugin): Answer<Unit> {
        delay(WAIT)
        val now = InstalledPlugin(plugin.info, enabled = true, catalogue = plugin.catalogue)
        if (installed.value.any { it.info.id == plugin.info.id })
            return change(plugin.info.id) { now.copy(previous = it.info.version) }
        installed.update { it + now }
        return Answer.Ok(Unit)
    }

    override suspend fun read(file: ByteArray) =
        if (file.isEmpty()) Answer.Failed(Problem.NOT_FOUND)
        else Answer.Ok(AvailablePlugin(offered[0], null))

    override suspend fun update(): List<PluginProblem> {
        delay(WAIT)
        return emptyList()
    }

    override suspend fun goBack(id: String) =
        change(id) { it.copy(info = it.info.copy(version = it.previous ?: 1), previous = null) }

    override suspend fun remove(id: String) = change(id) { null }

    override suspend fun enable(id: String, enabled: Boolean) =
        change(id) { it.copy(enabled = enabled) }

    override suspend fun order(ids: List<String>): Answer<Unit> {
        installed.update { all -> all.sortedBy { ids.indexOf(it.info.id) } }
        return Answer.Ok(Unit)
    }

    private companion object {
        const val WAIT = 50L
    }
}
