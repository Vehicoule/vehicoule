package org.vehicoule.engine.plugins

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Problem

class LocalPluginsUpdateTest {
    private val db = TempDb()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `update installs newer versions from their own catalogue when hosts are unchanged or fewer`() =
        runBlocking {
            val key1 = SigningKey()
            val key2 = SigningKey()
            val http = FakeHttp()
            val oursUrl = "https://ours.example/catalogue.json"
            val otherUrl = "https://other.example/catalogue.json"
            val ours = OurCatalogue(oursUrl, "Ours", key1.publicKeyBase64)

            serveCatalogue(
                http,
                oursUrl,
                "Ours",
                key1,
                listOf(
                    CataloguePluginSpec(
                        id = "alpha",
                        version = 1,
                        hosts = listOf("alpha.example", "cdn.alpha.example"),
                    ),
                ),
            )
            // Another catalogue offers a much higher version for alpha: must be ignored.
            serveCatalogue(
                http,
                otherUrl,
                "Other",
                key2,
                listOf(
                    CataloguePluginSpec(
                        id = "alpha",
                        version = 99,
                        hosts = listOf("alpha.example"),
                    ),
                ),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))
                val alphaV1 =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single {
                        it.info.id == "alpha"
                    }
                assertEquals(Answer.Ok(Unit), plugins.install(alphaV1))

                // File-installed plugin must not be touched by update.
                val filePlugin =
                    assertIs<Answer.Ok<AvailablePlugin>>(
                            plugins.read(makePluginJs("local", version = 1).encodeToByteArray()),
                        )
                        .value
                assertEquals(Answer.Ok(Unit), plugins.install(filePlugin))

                // Only other has v99: update must leave alpha at v1.
                assertEquals(Answer.Ok(Unit), plugins.update())
                assertEquals(
                    1,
                    plugins.installed.value.first { it.info.id == "alpha" }.info.version,
                )

                // Now ours publishes v2 with fewer hosts: update installs it automatically.
                val v2Code =
                    makePluginJs(id = "alpha", version = 2, hosts = listOf("alpha.example"))
                        .encodeToByteArray()
                serveCatalogue(
                    http,
                    oursUrl,
                    "Ours",
                    key1,
                    listOf(
                        CataloguePluginSpec(
                            id = "alpha",
                            version = 2,
                            hosts = listOf("alpha.example"),
                            code = v2Code,
                        ),
                    ),
                )
                assertEquals(Answer.Ok(Unit), plugins.update())
                val updated =
                    plugins.installed.await {
                        it.firstOrNull { p -> p.info.id == "alpha" }?.info?.version == 2
                    }
                val alphaNow = updated.first { it.info.id == "alpha" }
                assertNull(alphaNow.update)
                assertEquals(listOf("alpha.example"), alphaNow.info.hosts)
                assertEquals(v2Code.decodeToString(), plugins.plugin("alpha")?.code)
                assertEquals(1, updated.first { it.info.id == "local" }.info.version)
            }
        }

    @Test
    fun `update holds newer versions asking for more hosts in InstalledPlugin update until installed, even after restart`() =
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
                listOf(CataloguePluginSpec("alpha", version = 1, hosts = listOf("alpha.example"))),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                val v1 =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
                assertEquals(Answer.Ok(Unit), plugins.install(v1))

                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec(
                            "alpha",
                            version = 2,
                            hosts = listOf("alpha.example", "extra.example"),
                        ),
                    ),
                )
                assertEquals(Answer.Ok(Unit), plugins.update())
                val held =
                    plugins.installed
                        .await { it.singleOrNull()?.update?.info?.version == 2 }
                        .single()
                assertEquals(1, held.info.version)
                assertEquals(listOf("alpha.example", "extra.example"), held.update?.info?.hosts)
            }

            // Restart and run update again: still waiting for user consent, not auto-installed.
            db.reopen()
            db.withPlugins(http, ours) { plugins, _ ->
                assertEquals(Answer.Ok(Unit), plugins.update())
                val held =
                    plugins.installed
                        .await { it.singleOrNull()?.update?.info?.version == 2 }
                        .single()
                assertEquals(1, held.info.version)
                val pending = checkNotNull(held.update)

                assertEquals(Answer.Ok(Unit), plugins.install(pending))
                val upgraded =
                    plugins.installed.await { it.singleOrNull()?.info?.version == 2 }.single()
                assertNull(upgraded.update)
                assertEquals(
                    listOf("alpha.example", "extra.example"),
                    plugins.plugin("alpha")?.hosts,
                )
            }
        }

    @Test
    fun `update undoes a broken or mismatching version and keeps the old one in use`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
            val v1Code = makePluginJs("alpha", version = 1).encodeToByteArray()
            serveCatalogue(
                http,
                url,
                "Ours",
                key,
                listOf(CataloguePluginSpec("alpha", version = 1, code = v1Code)),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                val v1 =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
                assertEquals(Answer.Ok(Unit), plugins.install(v1))

                // v2 crashes on start.
                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec(
                            "alpha",
                            version = 2,
                            code = "throw new Error('broken');".encodeToByteArray(),
                        ),
                    ),
                )
                plugins.update()
                assertEquals(1, plugins.installed.value.single().info.version)
                assertEquals(v1Code.decodeToString(), plugins.plugin("alpha")?.code)

                // v3's internal manifest disagrees with catalogue entry.
                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec(
                            "alpha",
                            version = 3,
                            code = makePluginJs("alpha", version = 99).encodeToByteArray(),
                        ),
                    ),
                )
                plugins.update()
                assertEquals(1, plugins.installed.value.single().info.version)
                assertEquals(v1Code.decodeToString(), plugins.plugin("alpha")?.code)
            }
        }

    @Test
    fun `keeps at most two versions with code and uses the version selected by plugin version`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
            val v1 =
                makePluginJs(
                    "alpha",
                    version = 1,
                    body = "async search() { return { items: [] }; } /* v1 */",
                )
            val v2 =
                makePluginJs(
                    "alpha",
                    version = 2,
                    body = "async search() { return { items: [] }; } /* v2 */",
                )
            val v3 =
                makePluginJs(
                    "alpha",
                    version = 3,
                    body = "async search() { return { items: [] }; } /* v3 */",
                )

            serveCatalogue(
                http,
                url,
                "Ours",
                key,
                listOf(CataloguePluginSpec("alpha", version = 1, code = v1.encodeToByteArray())),
            )
            db.withPlugins(http, ours) { plugins, _ ->
                val avail =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
                assertEquals(Answer.Ok(Unit), plugins.install(avail))

                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec("alpha", version = 2, code = v2.encodeToByteArray()),
                    ),
                )
                assertEquals(Answer.Ok(Unit), plugins.update())
                plugins.installed.await { it.singleOrNull()?.info?.version == 2 }

                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec("alpha", version = 3, code = v3.encodeToByteArray()),
                    ),
                )
                assertEquals(Answer.Ok(Unit), plugins.update())
                plugins.installed.await { it.singleOrNull()?.info?.version == 3 }
            }

            // Exactly two versions kept (v2 and v3), code included.
            assertEquals(listOf(2 to v2, 3 to v3), db.pluginVersions("alpha"))

            // Changing plugin.version back to 2 selects v2's code.
            db.database.close()
            db.setActiveVersion("alpha", 2)
            db.reopen()
            db.withPlugins(http, ours) { plugins, _ ->
                val rolledBack = plugins.installed.await { it.size == 1 }.single()
                assertEquals(2, rolledBack.info.version)
                assertEquals(v2, plugins.plugin("alpha")?.code)
            }
        }

    @Test
    fun `failing becomes true after PLUGIN_FAILED, false after success, and is kept in memory only`() =
        runBlocking {
            val http = FakeHttp()
            val flakyCode =
                makePluginJs(
                    id = "flaky",
                    hosts = listOf("flaky.example"),
                    body =
                        """
                        async search({ text }) {
                          if (text === "not_found") throw Object.assign(new Error(), { code: "not_found" });
                          if (text === "boom") throw Object.assign(new Error(), { code: "changed" });
                          return { items: [] };
                        }
                        """
                            .trimIndent(),
                )

            db.withPlugins(http) { plugins, runner ->
                val avail =
                    assertIs<Answer.Ok<AvailablePlugin>>(
                            plugins.read(flakyCode.encodeToByteArray()),
                        )
                        .value
                assertEquals(Answer.Ok(Unit), plugins.install(avail))
                val p = checkNotNull(plugins.plugin("flaky"))
                assertFalse(plugins.installed.await { it.size == 1 }.single().failing)

                // NOT_FOUND is not PLUGIN_FAILED: failing stays false.
                assertEquals(
                    Answer.Failed(Problem.NOT_FOUND),
                    runner.search(p, SearchQuery("not_found")),
                )
                assertFalse(plugins.installed.value.single().failing)

                // PLUGIN_FAILED sets failing = true.
                assertEquals(
                    Answer.Failed(Problem.PLUGIN_FAILED),
                    runner.search(p, SearchQuery("boom")),
                )
                assertTrue(plugins.installed.await { it.single().failing }.single().failing)

                // A success clears failing back to false.
                assertIs<Answer.Ok<*>>(runner.search(p, SearchQuery("ok")))
                assertFalse(plugins.installed.await { !it.single().failing }.single().failing)

                // Trigger failing = true again before simulating restart.
                assertEquals(
                    Answer.Failed(Problem.PLUGIN_FAILED),
                    runner.search(p, SearchQuery("boom")),
                )
                plugins.installed.await { it.single().failing }
            }

            // Fresh LocalPlugins on the same DB: failing is in memory only, so it starts false.
            db.reopen()
            db.withPlugins(http) { plugins, _ ->
                assertFalse(plugins.installed.await { it.size == 1 }.single().failing)
            }
        }
}
