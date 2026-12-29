package org.vehicoule.engine.plugins

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.itemId
import org.vehicoule.engine.keep

class LocalPluginsLifecycleTest {
    private val db = TempDb()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `remove forgets plugin code while keeping library items and sources`() = runBlocking {
        val http = FakeHttp()
        val code = makePluginJs("alpha").encodeToByteArray()

        db.withPlugins(http) { plugins, _ ->
            val avail = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(code)).value
            assertEquals(Answer.Ok(Unit), plugins.install(avail))

            val source = Source("alpha", "t1")
            db.database.use {
                keep(
                    Item(itemId(source), Universe.MUSIC, Kind.TRACK, "Saved Song", source = source),
                )
            }

            plugins.remove("alpha")
            plugins.installed.await { it.isEmpty() }
            assertNull(plugins.plugin("alpha"))
        }

        assertEquals(0L, db.countRows("plugin", "id = 'alpha'"))
        assertEquals(0L, db.countRows("plugin_version", "plugin_id = 'alpha'"))
        assertEquals(1L, db.countRows("item"))
        assertEquals(1L, db.countRows("source", "plugin_id = 'alpha' AND external_id = 't1'"))
    }

    @Test
    fun `removing and reinstalling a plugin requires fresh host consent and treats it as new`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
            serveCatalogue(
                http,
                url,
                "Ours",
                key,
                listOf(
                    CataloguePluginSpec("alpha", hosts = listOf("alpha.example", "extra.example")),
                    CataloguePluginSpec("beta", hosts = listOf("beta.example")),
                ),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                val alpha = avail.first { it.info.id == "alpha" }
                val beta = avail.first { it.info.id == "beta" }
                assertEquals(Answer.Ok(Unit), plugins.install(alpha))
                assertEquals(Answer.Ok(Unit), plugins.install(beta))

                plugins.remove("alpha")
                plugins.installed.await { it.map { p -> p.info.id } == listOf("beta") }

                // Old consent for extra.example is forgotten: passing fewer accepted hosts is
                // refused.
                val staleConsent =
                    alpha.copy(info = alpha.info.copy(hosts = listOf("alpha.example")))
                assertEquals(Answer.Failed(Problem.UNAVAILABLE), plugins.install(staleConsent))

                // Reinstalling with fresh consent puts alpha last, enabled.
                assertEquals(Answer.Ok(Unit), plugins.install(alpha))
                val installed = plugins.installed.await { it.size == 2 }
                assertEquals(listOf("beta", "alpha"), installed.map { it.info.id })
                assertTrue(installed.last().enabled)
            }
        }

    @Test
    fun `order puts known IDs first, ignores unknown IDs, and keeps omitted ones after in previous order`() =
        runBlocking {
            val http = FakeHttp()
            db.withPlugins(http) { plugins, _ ->
                for (id in listOf("a", "b", "c", "d")) {
                    val avail =
                        assertIs<Answer.Ok<AvailablePlugin>>(
                                plugins.read(makePluginJs(id).encodeToByteArray()),
                            )
                            .value
                    assertEquals(Answer.Ok(Unit), plugins.install(avail))
                }
                plugins.order(listOf("c", "unknown", "a"))
                val ordered =
                    plugins.installed.await {
                        it.map { p -> p.info.id } == listOf("c", "a", "b", "d")
                    }
                assertEquals(listOf("c", "a", "b", "d"), ordered.map { it.info.id })
                assertEquals(
                    listOf("c", "a", "b", "d"),
                    plugins.able(Universe.MUSIC, Ability.SEARCH).map { it.id },
                )
            }

            db.reopen()
            db.withPlugins(http) { plugins, _ ->
                val persisted = plugins.installed.await { it.size == 4 }
                assertEquals(listOf("c", "a", "b", "d"), persisted.map { it.info.id })
            }
        }

    @Test
    fun `abilities is the union over enabled plugins per universe, and enable updates able and plugin`() =
        runBlocking {
            val http = FakeHttp()
            db.withPlugins(http) { plugins, _ ->
                val north =
                    assertIs<Answer.Ok<AvailablePlugin>>(
                            plugins.read(loadProvider("north").encodeToByteArray()),
                        )
                        .value
                val south =
                    assertIs<Answer.Ok<AvailablePlugin>>(
                            plugins.read(loadProvider("south").encodeToByteArray()),
                        )
                        .value
                assertEquals(Answer.Ok(Unit), plugins.install(north))
                assertEquals(Answer.Ok(Unit), plugins.install(south))

                val allAbilities = Ability.entries.toSet()
                plugins.abilities.await {
                    it[Universe.MUSIC] == allAbilities &&
                        it[Universe.VIDEO] == allAbilities &&
                        it[Universe.BOOKS] == allAbilities
                }
                assertEquals(
                    listOf("north", "south"),
                    plugins.able(Universe.MUSIC, Ability.SEARCH).map { it.id },
                )

                plugins.enable("north", false)
                plugins.installed.await { !it.first { p -> p.info.id == "north" }.enabled }
                val reduced =
                    plugins.abilities.await {
                        it[Universe.MUSIC] == setOf(Ability.SEARCH, Ability.RADIO, Ability.OPEN) &&
                            it[Universe.VIDEO].orEmpty().isEmpty() &&
                            it[Universe.BOOKS].orEmpty().isEmpty()
                    }
                assertEquals(
                    setOf(Ability.SEARCH, Ability.RADIO, Ability.OPEN),
                    reduced[Universe.MUSIC],
                )
                assertNull(plugins.plugin("north"))
                assertEquals(
                    listOf("south"),
                    plugins.able(Universe.MUSIC, Ability.SEARCH).map { it.id },
                )

                plugins.enable("north", true)
                plugins.abilities.await { it[Universe.VIDEO] == allAbilities }
                assertNotNull(plugins.plugin("north"))
                assertEquals(
                    listOf("north", "south"),
                    plugins.able(Universe.MUSIC, Ability.SEARCH).map { it.id },
                )
            }
        }
}
