package org.vehicoule.engine.plugins

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

class LocalPluginsTest {
    private val db = TempDb()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `install verifies manifest regardless of list order, enables the plugin, and appends it last`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
            val northCode = loadProvider("north").encodeToByteArray()
            val southCode = loadProvider("south").encodeToByteArray()
            // Reversed list orders in the catalogue entry must still agree with north.js's
            // manifest.
            val northSpec =
                CataloguePluginSpec(
                    id = "north",
                    name = "North",
                    version = 1,
                    universes = listOf("books", "video", "music"),
                    methods = listOf("lyrics", "open", "radio", "details", "browse", "search"),
                    hosts = listOf("*.north.example", "north.example"),
                    code = northCode,
                )
            val southSpec =
                CataloguePluginSpec(
                    id = "south",
                    name = "South",
                    version = 1,
                    universes = listOf("music"),
                    methods = listOf("open", "radio", "search"),
                    hosts = listOf("south.example"),
                    code = southCode,
                )
            serveCatalogue(http, url, "Ours", key, listOf(northSpec, southSpec))

            db.withPlugins(http, ours) { plugins, _ ->
                val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(
                    Answer.Ok(Unit),
                    plugins.install(avail.first { it.info.id == "north" }),
                )
                assertEquals(
                    Answer.Ok(Unit),
                    plugins.install(avail.first { it.info.id == "south" }),
                )

                val installed = plugins.installed.await { it.size == 2 }
                assertEquals(listOf("north", "south"), installed.map { it.info.id })
                assertTrue(installed.all { it.enabled && !it.failing && it.update == null })
                assertEquals(loadProvider("north"), plugins.plugin("north")?.code)
                assertEquals(loadProvider("south"), plugins.plugin("south")?.code)
            }
        }

    @Test
    fun `install fails with PLUGIN_FAILED and writes nothing when manifest disagrees or code fails to start`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
            val specs =
                listOf(
                    CataloguePluginSpec(
                        id = "bad-id",
                        code = makePluginJs(id = "other").encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "bad-ver",
                        version = 1,
                        code = makePluginJs(id = "bad-ver", version = 2).encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "bad-contract",
                        code = makePluginJs(id = "bad-contract", contract = 2).encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "bad-uni",
                        universes = listOf("music"),
                        code =
                            makePluginJs(id = "bad-uni", universes = listOf("video"))
                                .encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "bad-methods",
                        methods = listOf("search"),
                        code =
                            makePluginJs(id = "bad-methods", methods = listOf("search", "open"))
                                .encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "bad-hosts",
                        hosts = listOf("a.example"),
                        code =
                            makePluginJs(id = "bad-hosts", hosts = listOf("b.example"))
                                .encodeToByteArray(),
                    ),
                    CataloguePluginSpec(
                        id = "broken-js",
                        code = "throw new Error('fail on load');".encodeToByteArray(),
                    ),
                )
            serveCatalogue(http, url, "Ours", key, specs)

            db.withPlugins(http, ours) { plugins, _ ->
                val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                for (entry in avail) {
                    assertEquals(
                        Answer.Failed(Problem.PLUGIN_FAILED),
                        plugins.install(entry),
                        entry.info.id,
                    )
                }
                assertTrue(plugins.installed.value.isEmpty())
            }
            assertEquals(0L, db.countRows("plugin"))
            assertEquals(0L, db.countRows("plugin_version"))
        }

    @Test
    fun `install fails with UNAVAILABLE when the catalogue now asks for more hosts than accepted`() =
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
                listOf(CataloguePluginSpec(id = "alpha", hosts = listOf("alpha.example"))),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                val accepted =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
                // Catalogue silently adds a new host before the user's install call runs.
                serveCatalogue(
                    http,
                    url,
                    "Ours",
                    key,
                    listOf(
                        CataloguePluginSpec(
                            id = "alpha",
                            hosts = listOf("alpha.example", "extra.example"),
                        ),
                    ),
                )
                assertEquals(Answer.Failed(Problem.UNAVAILABLE), plugins.install(accepted))
                assertTrue(plugins.installed.value.isEmpty())
            }
        }

    @Test
    fun `installing an older version from a catalogue is refused`() = runBlocking {
        val key = SigningKey()
        val http = FakeHttp()
        val url = "https://ours.example/catalogue.json"
        val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
        serveCatalogue(http, url, "Ours", key, listOf(CataloguePluginSpec("alpha", version = 2)))

        db.withPlugins(http, ours) { plugins, _ ->
            val v2 = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
            assertEquals(Answer.Ok(Unit), plugins.install(v2))

            serveCatalogue(
                http,
                url,
                "Ours",
                key,
                listOf(CataloguePluginSpec("alpha", version = 1)),
            )
            val v1 = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
            assertIs<Answer.Failed>(plugins.install(v1))
            assertEquals(2, plugins.installed.await { it.size == 1 }.single().info.version)
        }
    }

    @Test
    fun `read inspects manifest with null catalogue and install uses that file without network`() =
        runBlocking {
            val http = FakeHttp()
            val northBytes = loadProvider("north").encodeToByteArray()

            db.withPlugins(http) { plugins, _ ->
                val read = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(northBytes)).value
                assertNull(read.catalogue)
                assertEquals("north", read.info.id)
                assertEquals(1, read.info.version)
                assertEquals(
                    setOf(Universe.MUSIC, Universe.VIDEO, Universe.BOOKS),
                    read.info.universes,
                )
                assertEquals(Ability.entries.toSet(), read.info.abilities)
                assertEquals(listOf("north.example", "*.north.example"), read.info.hosts)

                assertEquals(Answer.Ok(Unit), plugins.install(read))
                assertEquals(
                    listOf("north"),
                    plugins.installed.await { it.size == 1 }.map { it.info.id },
                )
                assertEquals(loadProvider("north"), plugins.plugin("north")?.code)
                assertTrue(http.requests.isEmpty())

                // Invalid or oversized files are refused by read.
                assertIs<Answer.Failed>(plugins.read("not js {{{".encodeToByteArray()))
                assertIs<Answer.Failed>(
                    plugins.read(makePluginJs("bad", contract = 2).encodeToByteArray()),
                )
                assertIs<Answer.Failed>(
                    plugins.read(makePluginJs("bad", hosts = listOf("*")).encodeToByteArray()),
                )
                val huge =
                    (makePluginJs("big") + "\n//" + "x".repeat(2 * 1024 * 1024 + 1024))
                        .encodeToByteArray()
                assertIs<Answer.Failed>(plugins.read(huge))
            }
        }

    @Test
    fun `installing an older version from a file is allowed`() = runBlocking {
        val http = FakeHttp()
        val v2Bytes = makePluginJs("alpha", version = 2).encodeToByteArray()
        val v1Bytes = makePluginJs("alpha", version = 1).encodeToByteArray()

        db.withPlugins(http) { plugins, _ ->
            val v2 = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(v2Bytes)).value
            assertEquals(Answer.Ok(Unit), plugins.install(v2))

            val v1 = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(v1Bytes)).value
            assertEquals(Answer.Ok(Unit), plugins.install(v1))
            val active = plugins.installed.await { it.singleOrNull()?.info?.version == 1 }
            assertEquals(1, active.single().info.version)
            assertEquals(v1Bytes.decodeToString(), plugins.plugin("alpha")?.code)
        }
    }

    @Test
    fun `another catalogue never replaces a plugin, even with a newer version`() = runBlocking {
        val key = SigningKey()
        val http = FakeHttp()
        val url = "https://ours.example/catalogue.json"
        val otherUrl = "https://other.example/catalogue.json"
        val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)
        serveCatalogue(http, url, "Ours", key, listOf(CataloguePluginSpec("alpha", version = 1)))
        val newer = listOf(CataloguePluginSpec("alpha", version = 2))
        serveCatalogue(http, otherUrl, "Other", SigningKey(), newer)

        db.withPlugins(http, ours) { plugins, _ ->
            val v1 = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
            assertEquals(Answer.Ok(Unit), plugins.install(v1))
            assertIs<Answer.Ok<Catalogue>>(plugins.addCatalogue(otherUrl))

            val theirs = v1.copy(info = v1.info.copy(version = 2), catalogue = otherUrl)
            assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), plugins.install(theirs))
            assertEquals(1, plugins.installed.value.single().info.version)
        }
    }

    @Test
    fun `a file plugin never replaces a catalogue plugin and the reverse`() = runBlocking {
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
                CataloguePluginSpec("alpha", version = 1),
                CataloguePluginSpec("beta", version = 2),
            ),
        )

        db.withPlugins(http, ours) { plugins, _ ->
            val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
            assertEquals(Answer.Ok(Unit), plugins.install(avail.first { it.info.id == "alpha" }))

            // File v2 cannot replace catalogue v1.
            val alphaFileV2 =
                assertIs<Answer.Ok<AvailablePlugin>>(
                        plugins.read(makePluginJs("alpha", version = 2).encodeToByteArray()),
                    )
                    .value
            assertIs<Answer.Failed>(plugins.install(alphaFileV2))
            assertEquals(1, plugins.installed.value.first { it.info.id == "alpha" }.info.version)

            // Catalogue v2 cannot replace file v1.
            val betaFileV1 =
                assertIs<Answer.Ok<AvailablePlugin>>(
                        plugins.read(makePluginJs("beta", version = 1).encodeToByteArray()),
                    )
                    .value
            assertEquals(Answer.Ok(Unit), plugins.install(betaFileV1))
            assertIs<Answer.Failed>(plugins.install(avail.first { it.info.id == "beta" }))
            assertEquals(1, plugins.installed.value.first { it.info.id == "beta" }.info.version)
        }
    }

    @Test
    fun `concurrent installs of the same plugin run one after the other without corrupting state`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://ours.example/catalogue.json"
            val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)

            val v1Code = makePluginJs("alpha", version = 1).encodeToByteArray()
            val v2Code = makePluginJs("alpha", version = 2).encodeToByteArray()
            val v1Spec =
                CataloguePluginSpec(
                    "alpha",
                    version = 1,
                    file = "plugins/alpha-v1.js",
                    code = v1Code,
                )
            val v2Spec =
                CataloguePluginSpec(
                    "alpha",
                    version = 2,
                    file = "plugins/alpha-v2.js",
                    code = v2Code,
                )

            serveCatalogue(http, url, "Ours", key, listOf(v1Spec))
            val v1DownloadStarted = CompletableDeferred<Unit>()
            val allowV1Download = CompletableDeferred<Unit>()

            db.withPlugins(http, ours) { plugins, _ ->
                val availV1 =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()

                // Hold v1's file download until v2's install is launched concurrently.
                http.route("https://ours.example/plugins/alpha-v1.js") {
                    v1DownloadStarted.complete(Unit)
                    allowV1Download.await()
                    FakeReply.bytes(v1Code)
                }

                val firstInstall = async { plugins.install(availV1) }
                withTimeout(5_000) {
                    v1DownloadStarted.await()

                    // Publish v2 and start a concurrent install of the same plugin ID.
                    serveCatalogue(http, url, "Ours", key, listOf(v2Spec))
                    val availV2 =
                        assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available())
                            .value
                            .single()
                    val secondInstall =
                        async(start = CoroutineStart.UNDISPATCHED) { plugins.install(availV2) }

                    allowV1Download.complete(Unit)
                    assertEquals(Answer.Ok(Unit), firstInstall.await())
                    assertEquals(Answer.Ok(Unit), secondInstall.await())
                }

                val installed = plugins.installed.await { it.singleOrNull()?.info?.version == 2 }
                assertEquals(2, installed.single().info.version)
            }
            assertEquals(listOf(1, 2), db.pluginVersions("alpha").map { it.first })
        }
}
