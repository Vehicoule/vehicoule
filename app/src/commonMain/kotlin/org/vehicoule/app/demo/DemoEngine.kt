package org.vehicoule.app.demo

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Available
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Catalogue
import org.vehicoule.api.Download
import org.vehicoule.api.Downloads
import org.vehicoule.api.Engine
import org.vehicoule.api.Found
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.Player
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Plugins
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Row
import org.vehicoule.api.Settings
import org.vehicoule.api.Storage
import org.vehicoule.api.Universe

/**
 * The same border as the real engine, with fixed data: screens are built and tested on it. Nothing
 * is kept or sent. It starts without a playlist, unless it gets [samples].
 */
class DemoEngine(samples: Boolean = false) : Engine {
    override val library: Library = DemoLibrary(samples)
    override val player: Player = DemoPlayer()

    override suspend fun ready() = Unit

    override val online =
        object : Online {
            override val connected = MutableStateFlow(true)

            override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> =
                flowOf(
                    Found(
                        ItemList(
                            DemoItems.all.filter {
                                it.universe == universe && (kinds.isEmpty() || it.kind in kinds)
                            },
                        ),
                    ),
                )

            override fun page(place: Place): Flow<Page> {
                val universe =
                    when (place) {
                        is Place.Home -> place.universe
                        is Place.Explore -> place.universe
                        is Place.Inside -> place.universe
                    }
                return flowOf(
                    Page(listOf(Row("Made up", DemoItems.all.filter { it.universe == universe }))),
                )
            }

            override suspend fun more(next: Next) = Answer.Ok(ItemList(emptyList()))

            override suspend fun morePage(next: Next) = Answer.Ok(Page())

            override suspend fun lyrics(item: Item) =
                Answer.Ok(
                    Lyrics.Synced(
                        List(20) {
                            Lyrics.Line(it * 4_000L, "Line ${it + 1} of a song that does not exist")
                        },
                    ),
                )
        }

    override val downloads =
        object : Downloads {
            override val states = MutableStateFlow(emptyMap<ItemId, Download>())
            override val asked = MutableStateFlow(emptyList<Item>())
            override val storage = MutableStateFlow(Storage())

            override fun start(item: Item) = Unit

            override fun startList(list: ItemId) = Unit

            override fun pause(ids: Set<ItemId>) = Unit

            override fun resume(ids: Set<ItemId>) = Unit

            override suspend fun remove(ids: Set<ItemId>) = Unit
        }

    override val plugins =
        object : Plugins {
            private val none = Answer.Failed(Problem.UNAVAILABLE)
            override val installed = MutableStateFlow(emptyList<InstalledPlugin>())
            override val catalogues = MutableStateFlow(emptyList<Catalogue>())
            override val abilities =
                MutableStateFlow(Universe.entries.associateWith { Ability.entries.toSet() })

            override suspend fun addCatalogue(url: String): Answer<Catalogue> = none

            override suspend fun removeCatalogue(url: String) = Answer.Ok(Unit)

            override suspend fun available() = Available(emptyList())

            override suspend fun install(plugin: AvailablePlugin): Answer<Unit> = none

            override suspend fun read(file: ByteArray): Answer<AvailablePlugin> = none

            override suspend fun update() = emptyList<PluginProblem>()

            override suspend fun goBack(id: String): Answer<Unit> = none

            override suspend fun remove(id: String) = Answer.Ok(Unit)

            override suspend fun enable(id: String, enabled: Boolean) = Answer.Ok(Unit)

            override suspend fun order(ids: List<String>) = Answer.Ok(Unit)
        }

    override val settings =
        object : Settings {
            override val values = MutableStateFlow(Preferences())

            override suspend fun set(values: Preferences): Answer<Unit> {
                this.values.value = values
                return Answer.Ok(Unit)
            }

            override val lastBackupMs = MutableStateFlow<Long?>(null)

            override suspend fun backup() = ByteArray(0)

            override suspend fun readBackup(file: ByteArray): Answer<BackupSummary> =
                Answer.Failed(Problem.NOT_FOUND)

            override suspend fun restore(file: ByteArray): Answer<Unit> =
                Answer.Failed(Problem.NOT_FOUND)
        }
}
