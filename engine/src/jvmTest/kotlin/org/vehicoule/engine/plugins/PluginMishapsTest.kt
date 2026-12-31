package org.vehicoule.engine.plugins

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.ItemList
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Limits
import org.vehicoule.engine.SqliteDriver

/** What happens at the wrong moment, or comes too late. */
class PluginMishapsTest {
    private val db = TempDb()
    private val http = FakeHttp()
    private val key = SigningKey()
    private val url = "https://ours.example/catalogue.json"
    private val ours = OurCatalogue(url, "Ours", key.publicKeyBase64)

    @AfterTest fun tearDown() = db.close()

    private fun publish(vararg plugins: CataloguePluginSpec) =
        serveCatalogue(http, url, "Ours", key, plugins.toList())

    private suspend fun LocalPlugins.installOnly(): Answer<Unit> =
        install(assertIs<Answer.Ok<List<AvailablePlugin>>>(available()).value.single())

    private suspend fun LocalPlugins.readFile(bytes: ByteArray) =
        assertIs<Answer.Ok<AvailablePlugin>>(read(bytes)).value

    @Test
    fun `of two files that say the same about themselves, the chosen one is installed`() =
        runBlocking {
            db.withPlugins(http) { plugins, _ ->
                val (one, two) = listOf("one", "two").map { makePluginJs("same") + "// $it" }
                val bytes = one.encodeToByteArray()
                val first = plugins.readFile(bytes)
                bytes.fill(0)
                val second = plugins.readFile(two.encodeToByteArray())
                assertEquals(Answer.Ok(Unit), plugins.install(second))
                assertEquals(two, plugins.plugin("same")?.code)
                assertEquals(Answer.Ok(Unit), plugins.install(first))
                assertEquals(one, plugins.plugin("same")?.code)
            }
        }

    @Test
    fun `an update that cannot be downloaded is said`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            val next = CataloguePluginSpec("alpha", version = 2)
            publish(next)
            http.routeFailure(resolveUrl(url, next.file), HttpFailed.Reason.OFFLINE)
            assertEquals(listOf(PluginProblem("alpha", Problem.OFFLINE)), plugins.update())
            assertEquals(1, plugins.installed.value.single().info.version)
        }
    }

    @Test
    fun `asking for less than before needs no new consent`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha", hosts = listOf("*.a.example")))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            publish(CataloguePluginSpec("alpha", version = 2, hosts = listOf("cdn.a.example")))
            assertEquals(emptyList(), plugins.update())
            assertEquals(listOf("cdn.a.example"), plugins.plugin("alpha")?.hosts)
            // All of its subdomains are more than one of them.
            publish(CataloguePluginSpec("alpha", version = 3, hosts = listOf("*.cdn.a.example")))
            assertEquals(emptyList(), plugins.update())
            assertEquals(3, plugins.installed.value.single().update?.version())
            assertEquals(2, plugins.installed.value.single().info.version)
        }
    }

    private fun AvailablePlugin.version() = info.version

    @Test
    fun `an earlier version comes back with its own hosts`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha", hosts = listOf("a.example", "b.example")))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            publish(CataloguePluginSpec("alpha", version = 2, hosts = listOf("a.example")))
            assertEquals(emptyList(), plugins.update())
            assertEquals(1, plugins.installed.value.single().previous)
            assertEquals(Answer.Ok(Unit), plugins.goBack("alpha"))
            assertEquals(listOf("a.example", "b.example"), plugins.plugin("alpha")?.hosts)
        }
    }

    @Test
    fun `the version left for the one before does not come back by itself`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            fun versions() = plugins.installed.value.single().let { it.info.version to it.previous }
            publish(CataloguePluginSpec("alpha"))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            assertEquals(Answer.Ok(Unit), plugins.goBack("alpha"))
            assertEquals(1 to null, versions())
            publish(CataloguePluginSpec("alpha", version = 2))
            assertEquals(emptyList(), plugins.update())
            assertEquals(2 to 1, versions())
            assertEquals(Answer.Ok(Unit), plugins.goBack("alpha"))
            assertEquals(emptyList(), plugins.update())
            assertEquals(1 to null, versions())
            // The next one is another chance, and so is what the user asks for.
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            assertEquals(2 to 1, versions())
            assertEquals(Answer.Ok(Unit), plugins.goBack("alpha"))
            publish(CataloguePluginSpec("alpha", version = 3))
            assertEquals(emptyList(), plugins.update())
            assertEquals(3 to 1, versions())
        }
    }

    @Test
    fun `a removed catalogue proposes nothing more`() = runBlocking {
        db.withPlugins(http) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            publish(CataloguePluginSpec("alpha", version = 2, hosts = listOf("new.example")))
            plugins.update()
            assertNotNull(plugins.installed.value.single().update)
            plugins.removeCatalogue(url)
            assertNull(plugins.installed.value.single().update)
        }
    }

    @Test
    fun `a server in trouble is not a bad signature`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            http.routeText("$url.sig", "", status = 503)
            assertEquals(mapOf(url to Problem.UNAVAILABLE), plugins.available().problems)
            http.routeText("$url.sig", "", status = 429)
            assertEquals(mapOf(url to Problem.TOO_MANY_REQUESTS), plugins.available().problems)
        }
    }

    private fun fetching(id: String, tail: String = "return { items: [] };") =
        Plugin(
            id,
            makePluginJs(
                id,
                body = "async search(q, host) { await host.fetch('https://$id.example/'); $tail }",
            ),
            listOf("$id.example"),
        )

    @Test
    fun `a server that refuses the connection is not the fault of the plugin`() = runBlocking {
        val runner = PluginRunner(http, { Locale("en", "US") })
        http.routeFailure("https://alpha.example/", HttpFailed.Reason.FAILED)
        val answer = runner.search(fetching("alpha"), SearchQuery("x"))
        assertEquals(Answer.Failed(Problem.UNAVAILABLE), answer)
        assertTrue(runner.failing.value.isEmpty())
    }

    @Test
    fun `a late answer of the old version says nothing of the new one`() = runBlocking {
        val runner = PluginRunner(http, { Locale("en", "US") })
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        http.route("https://alpha.example/") {
            asked.complete(Unit)
            answer.await()
            FakeReply.text("ok")
        }
        val old = fetching("alpha", "throw { code: 'rate_limited', retryAfterMs: 600000 };")
        val late = async { runner.search(old, SearchQuery("x")) }
        withTimeout(5_000) { asked.await() }
        runner.clearState("alpha")
        answer.complete(Unit)
        assertEquals(Answer.Failed(Problem.TOO_MANY_REQUESTS), late.await())
        assertIs<Answer.Ok<*>>(runner.search(fetching("alpha"), SearchQuery("x")))
        Unit
    }

    @Test
    fun `one plugin never takes every place, and nobody waits for ever`() =
        runBlocking<Unit> {
            http.route("https://slow.example/") { awaitCancellation() }
            http.routeText("https://quick.example/", "ok")
            val limits = Limits(totalMs = 600)
            val runner = PluginRunner(http, { Locale("en", "US") }, limits)
            val slow = List(12) { async { runner.search(fetching("slow"), SearchQuery("x")) } }
            withTimeout(400) {
                while (http.requests.size < 2) kotlinx.coroutines.yield()
                assertIs<Answer.Ok<*>>(runner.search(fetching("quick"), SearchQuery("x")))
            }
            // Twelve calls, two at a time, 600 ms each: most of them give up waiting.
            withTimeout(3_000) { slow.awaitAll() }
        }

    @Test
    fun `odd IDs are dropped and hidden characters removed`() = runBlocking {
        val body =
            """async search() { const item = (id, title) => ({ id, title, universe: "music", kind: "track" });
            return { items: [item("a".repeat(1001), "long"), item("a\u0000b", "null"), item("ok", "\u202egnp.exe")] }; }"""
        val plugin = Plugin("odd", makePluginJs("odd", body = body), listOf("odd.example"))
        val found = PluginRunner(http, { Locale("en", "US") }).search(plugin, SearchQuery("x"))
        assertEquals(
            listOf("gnp.exe"),
            assertIs<Answer.Ok<ItemList>>(found).value.items.map { it.title },
        )
    }

    @Test
    fun `a missing declared function leaves the working version in use`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            val code = makePluginJs("alpha", version = 2, body = "").encodeToByteArray()
            publish(CataloguePluginSpec("alpha", version = 2, code = code))
            val failure = Answer.Failed(Problem.PLUGIN_FAILED)
            assertEquals(listOf(PluginProblem("alpha", failure.problem)), plugins.update())
            assertEquals(failure, plugins.installOnly())
            assertEquals(failure, plugins.read(code))
            val partial = makePluginJs("partial", methods = listOf("search", "open"))
            assertEquals(failure, plugins.read(partial.encodeToByteArray()))
            assertEquals(listOf(1), db.pluginVersions("alpha").map { it.first })
        }
        db.reopen()
        db.withPlugins(http, ours) { plugins, runner ->
            val plugin = assertNotNull(plugins.plugin("alpha"))
            assertIs<Answer.Ok<*>>(runner.search(plugin, SearchQuery("x")))
        }
    }

    @Test
    fun `a late signature cannot revive a removed catalogue's proposal`() = runBlocking {
        db.withPlugins(http) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            val bytes =
                publish(CataloguePluginSpec("alpha", version = 2, hosts = listOf("new.example")))
            val asked = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            http.route("$url.sig") {
                asked.complete(Unit)
                resume.await()
                FakeReply.text(key.signBase64(bytes))
            }
            val update = async { plugins.update() }
            withTimeout(5_000) {
                asked.await()
                plugins.removeCatalogue(url)
            }
            resume.complete(Unit)
            assertEquals(emptyList(), update.await())
            assertNull(plugins.installed.value.single().update)
            plugins.update()
            assertNull(plugins.installed.value.single().update)
        }
    }

    @Test
    fun `an update says the problem of each plugin and still updates the others`() =
        runBlocking {
            db.withPlugins(http, ours) { plugins, _ ->
                val other = "https://other.example/index"
                publish(CataloguePluginSpec("alpha"))
                serveCatalogue(http, other, "Other", key, listOf(CataloguePluginSpec("beta")))
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(other))
                val entries = plugins.available().plugins
                for (entry in entries) assertEquals(Answer.Ok(Unit), plugins.install(entry))
                http.routeFailure(url, HttpFailed.Reason.TIMEOUT)
                serveCatalogue(
                    http,
                    other,
                    "Other",
                    key,
                    listOf(CataloguePluginSpec("beta", version = 2)),
                )
                val answer = plugins.update()
                assertEquals(
                    2,
                    plugins.installed.value.single { it.info.id == "beta" }.info.version,
                )
                assertEquals(listOf(PluginProblem("alpha", Problem.UNAVAILABLE)), answer)
                val bad = CataloguePluginSpec("beta", version = 3, declaredSha256 = "0".repeat(64))
                serveCatalogue(http, other, "Other", key, listOf(bad))
                assertEquals(
                    listOf(
                        PluginProblem("alpha", Problem.UNAVAILABLE),
                        PluginProblem("beta", Problem.PLUGIN_FAILED),
                    ),
                    plugins.update(),
                )
            }
        }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `the download deadline includes the body and respects a shorter caller timeout`() =
        runTest {
            val guarded = GuardedHttp(http, listOf("ours.example"))
            http.route(url) {
                delay(10_000)
                FakeReply(
                    onRead = { index ->
                        delay(11_000)
                        if (index < 4) byteArrayOf(1) else null
                    },
                )
            }
            val start = testScheduler.currentTime
            assertEquals(Answer.Failed(Problem.UNAVAILABLE), downloadBytes(guarded, url, 16, false))
            assertEquals(60_000L, testScheduler.currentTime - start)
            assertNull(withTimeoutOrNull(12_000) { downloadBytes(guarded, url, 16, false) })
            assertTrue(http.replies.all { it.closed })
        }

    @Test
    fun `a plugin installed from elsewhere is not offered`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            suspend fun offered() =
                plugins.available().plugins.map {
                    it.info.id
                }
            publish(CataloguePluginSpec("alpha"), CataloguePluginSpec("beta"))
            assertEquals(listOf("alpha", "beta"), offered())
            val file = plugins.readFile(makePluginJs("alpha").encodeToByteArray())
            assertEquals(Answer.Ok(Unit), plugins.install(file))
            assertEquals(listOf("beta"), offered())
            assertEquals(Answer.Ok(Unit), plugins.remove("alpha"))
            assertEquals(listOf("alpha", "beta"), offered())
        }
    }

    @Test
    fun `a catalogue added again, with another key or not, no longer updates its old plugins`() =
        runBlocking {
            db.withPlugins(http) { plugins, _ ->
                publish(CataloguePluginSpec("alpha"))
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
                assertEquals(Answer.Ok(Unit), plugins.installOnly())
                val next = listOf(CataloguePluginSpec("alpha", version = 2))
                for (signedBy in listOf(SigningKey(), key)) {
                    plugins.removeCatalogue(url)
                    serveCatalogue(http, url, "Ours", signedBy, next)
                    assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
                    assertEquals(emptyList(), plugins.update())
                    assertEquals(1, plugins.installed.value.single().info.version)
                    assertNotNull(plugins.plugin("alpha"))
                }
                // Only the user can choose this catalogue for it, by installing it again.
                assertEquals(emptyList(), plugins.available().plugins)
                assertEquals(Answer.Ok(Unit), plugins.remove("alpha"))
                assertEquals(Answer.Ok(Unit), plugins.installOnly())
                assertEquals(2, plugins.installed.value.single().info.version)
            }
        }

    @Test
    fun `the thread that asks checks no signature`() = runBlocking {
        val name = "asking thread"
        val checkers = ConcurrentLinkedQueue<String>()
        val signatures = Signatures { key, message, signature ->
            checkers += Thread.currentThread().name
            JvmSignatures.isValid(key, message, signature)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runner = PluginRunner(http, { Locale("en", "US") })
        val plugins = LocalPlugins(db.database, http, runner, signatures, null, scope)
        publish(CataloguePluginSpec("alpha"))
        Executors.newSingleThreadExecutor { Thread(it, name) }
            .asCoroutineDispatcher()
            .use { asking ->
                withContext(asking) {
                    assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
                    assertEquals(Answer.Ok(Unit), plugins.installOnly())
                    assertEquals(emptyList(), plugins.update())
                }
            }
        scope.cancel()
        assertEquals(4, checkers.size)
        assertTrue(checkers.none { it.startsWith(name) }, "$checkers")
    }

    @Test
    fun `only a full disk is reported as no space`() = runBlocking {
        db.withPlugins(http) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            db.database.use { pluginQueries.catalogues().executeAsList() }
            fun refuse(table: String, message: String) =
                SqliteDriver(db.path) {}
                    .use { driver ->
                        driver.execute(null, "DROP TRIGGER IF EXISTS refuse", 0)
                        driver.execute(
                            null,
                            "CREATE TRIGGER refuse BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, '$message'); END",
                            0,
                        )
                    }
            val full = "database or disk is full"
            refuse("catalogue", full)
            assertEquals(Answer.Failed(Problem.NO_SPACE), plugins.addCatalogue(url))
            refuse("catalogue", "broken")
            assertFailsWith<RuntimeException> { plugins.addCatalogue(url) }
            assertTrue(plugins.catalogues.value.isEmpty())

            val file = plugins.readFile(makePluginJs("alpha").encodeToByteArray())
            refuse("plugin", full)
            assertEquals(Answer.Failed(Problem.NO_SPACE), plugins.install(file))
            refuse("plugin", "broken")
            assertFailsWith<RuntimeException> { plugins.install(file) }
            assertTrue(plugins.installed.value.isEmpty())
        }
    }

    @Test
    fun `adding a catalogue again does not revive its unfinished download`() = runBlocking {
        db.withPlugins(http) { plugins, _ ->
            publish(CataloguePluginSpec("alpha"))
            assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            val next = CataloguePluginSpec("alpha", version = 2)
            publish(next)
            val asked = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            http.route(resolveUrl(url, next.file)) {
                asked.complete(Unit)
                resume.await()
                FakeReply.bytes(next.code)
            }
            val update = async { plugins.update() }
            withTimeout(5_000) {
                asked.await()
                plugins.removeCatalogue(url)
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
            }
            resume.complete(Unit)
            assertEquals(emptyList(), update.await())
            assertEquals(1, plugins.installed.value.single().info.version)
        }
    }
}
