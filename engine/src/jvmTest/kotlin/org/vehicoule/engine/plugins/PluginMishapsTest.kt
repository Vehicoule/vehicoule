package org.vehicoule.engine.plugins

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.ItemList
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Limits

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
            assertEquals(Answer.Failed(Problem.OFFLINE), plugins.update())
            assertEquals(1, plugins.installed.value.single().info.version)
        }
    }

    @Test
    fun `asking for less than before needs no new consent`() = runBlocking {
        db.withPlugins(http, ours) { plugins, _ ->
            publish(CataloguePluginSpec("alpha", hosts = listOf("*.a.example")))
            assertEquals(Answer.Ok(Unit), plugins.installOnly())
            publish(CataloguePluginSpec("alpha", version = 2, hosts = listOf("cdn.a.example")))
            assertEquals(Answer.Ok(Unit), plugins.update())
            assertEquals(listOf("cdn.a.example"), plugins.plugin("alpha")?.hosts)
            // All of its subdomains are more than one of them.
            publish(CataloguePluginSpec("alpha", version = 3, hosts = listOf("*.cdn.a.example")))
            assertEquals(Answer.Ok(Unit), plugins.update())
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
            assertEquals(Answer.Ok(Unit), plugins.update())
            db.setActiveVersion("alpha", 1)
            assertEquals(listOf("a.example", "b.example"), plugins.plugin("alpha")?.hosts)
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
            assertEquals(Answer.Failed(Problem.UNAVAILABLE), plugins.available())
            http.routeText("$url.sig", "", status = 429)
            assertEquals(Answer.Failed(Problem.TOO_MANY_REQUESTS), plugins.available())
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
}
