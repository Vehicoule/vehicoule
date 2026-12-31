package org.vehicoule.engine.plugins

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Problem
import org.vehicoule.engine.Limits

class PluginRunnerTest {
    private val hostile = Plugin("hostile", loadProvider("hostile"), listOf("hostile.example"))

    @Test
    fun `each call runs in a fresh script engine with no state kept between calls`() = runBlocking {
        val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })
        val first = assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("stateful")))
        val second = assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("stateful")))
        assertEquals("1", first.value.items.single().title)
        assertEquals("1", second.value.items.single().title)
    }

    @Test
    fun `plugin sees only host fetch, log, and locale with no timers, storage, modules, or eval escape`() =
        runBlocking {
            var currentLocale = Locale("fr", "FR")
            val runner = PluginRunner(FakeHttp(), { currentLocale })
            val first =
                assertIs<Answer.Ok<ItemList>>(
                        runner.search(hostile, SearchQuery("inspect-sandbox")),
                    )
                    .value
                    .items
                    .single()
                    .title
            assertEquals(
                "host=fetch,locale,log;locale=fr-FR;forbidden=;evalFetch=undefined;globals=",
                first,
            )

            currentLocale = Locale("ja", "JP")
            val second =
                assertIs<Answer.Ok<ItemList>>(
                        runner.search(hostile, SearchQuery("inspect-sandbox")),
                    )
                    .value
                    .items
                    .single()
                    .title
            assertTrue("locale=ja-JP" in second, second)
        }

    @Test
    fun `manifest returns the plugin manifest JSON and null when code fails to start`() =
        runBlocking {
            val runner =
                PluginRunner(
                    FakeHttp(),
                    { Locale("en", "US") },
                    Limits(computeMs = 200, totalMs = 1_000),
                )
            val raw = assertNotNull(runner.manifest(loadProvider("north")))
            val json = Json.parseToJsonElement(raw).jsonObject
            assertEquals("north", json["id"]?.jsonPrimitive?.content)
            assertEquals("1", json["version"]?.jsonPrimitive?.content)

            assertNull(runner.manifest("this is not valid js {{{"))
            assertNull(runner.manifest("throw new Error('boom')"))
            assertNull(runner.manifest("globalThis.__vehicoulePlugin = {}"))
            assertNull(runner.manifest("const x = 1;"))
            assertNull(runner.manifest("while (true) {}"))
        }

    @Test
    fun `host fetch enforces GuardedHttp and passes method, headers, body, and response`() =
        runBlocking {
            val fake = FakeHttp()
            fake.route("https://echo.example/api") { req ->
                FakeReply.text(
                    body =
                        "${req.method}:${req.headerIgnoreCase("x-in")}:${req.body?.decodeToString()}",
                    status = 201,
                    headers = mapOf("X-Out" to "pong"),
                )
            }
            val code =
                makePluginJs(
                    id = "echo",
                    hosts = listOf("echo.example"),
                    body =
                        """
                        async search(_q, host) {
                          const r = await host.fetch("https://echo.example/api", {
                            method: "POST",
                            headers: { "X-In": "ping" },
                            body: "hello",
                          });
                          return {
                            items: [{
                              id: "1",
                              universe: "music",
                              kind: "track",
                              title: r.status + "|" + r.headers["x-out"] + "|" + r.body,
                            }],
                          };
                        }
                        """
                            .trimIndent(),
                )
            val runner = PluginRunner(fake, { Locale("en", "US") })
            val ok =
                assertIs<Answer.Ok<ItemList>>(
                    runner.search(Plugin("echo", code, listOf("echo.example")), SearchQuery("x")),
                )
            assertEquals("201|pong|POST:ping:hello", ok.value.items.single().title)

            // Disallowed host never touches FakeHttp and rejects with code "blocked".
            fake.clearRecorded()
            val blocked =
                assertIs<Answer.Ok<ItemList>>(
                    runner.search(hostile, SearchQuery("catch-blocked")),
                )
            assertEquals("blocked", blocked.value.items.single().title)
            assertTrue(fake.requests.isEmpty())
        }

    @Test
    fun `limits stop endless loops, memory exhaustion, and stack overflow`() = runBlocking {
        val runner =
            PluginRunner(
                FakeHttp(),
                { Locale("en", "US") },
                Limits(computeMs = 200, totalMs = 1_500),
            )
        for (kind in listOf("loop", "memory", "stack")) {
            val answer = withTimeout(5_000) { runner.search(hostile, SearchQuery(kind)) }
            assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), answer, kind)
        }
    }

    @Test
    fun `waiting on network does not count as compute time, while totalMs caps the whole call`() =
        runBlocking {
            val fake = FakeHttp()
            fake.route("https://hostile.example/slow") {
                delay(350)
                FakeReply.text("arrived")
            }
            val runner =
                PluginRunner(
                    fake,
                    { Locale("en", "US") },
                    Limits(computeMs = 150, totalMs = 2_000),
                )
            val ok =
                assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("slow-fetch")))
            assertEquals("arrived", ok.value.items.single().title)

            // A stalled fetch past totalMs fails cleanly and never hangs.
            fake.route("https://hostile.example/slow") { awaitCancellation() }
            val tightRunner =
                PluginRunner(
                    fake,
                    { Locale("en", "US") },
                    Limits(computeMs = 500, totalMs = 300),
                )
            val started = TimeSource.Monotonic.markNow()
            val failed =
                withTimeout(3_000) { tightRunner.search(hostile, SearchQuery("slow-fetch")) }
            assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), failed)
            assertTrue(started.elapsedNow().inWholeMilliseconds < 2_500)
        }

    @Test
    fun `allows 64 requests per call and blocks the 65th`() = runBlocking {
        val fake = FakeHttp { FakeReply.text("ok") }
        val runner = PluginRunner(fake, { Locale("en", "US") })

        val ok = assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("many-64")))
        assertEquals("ok-64", ok.value.items.single().title)
        assertEquals(64, fake.requests.size)

        fake.clearRecorded()
        val blocked = assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("many-65")))
        assertEquals("blocked", blocked.value.items.single().title)
        assertEquals(64, fake.requests.size)
    }

    @Test
    fun `caps concurrent requests at 8 per call while extra requests wait`() = runBlocking {
        val maxInFlight = AtomicInteger(0)
        val inFlightFlow = MutableStateFlow(0)
        val inFlight = AtomicInteger(0)
        val gates = ConcurrentLinkedQueue<CompletableDeferred<Unit>>()

        val fake = FakeHttp {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            inFlightFlow.update { it + 1 }
            val gate = CompletableDeferred<Unit>()
            gates += gate
            try {
                gate.await()
                FakeReply.text("ok")
            } finally {
                inFlight.decrementAndGet()
                inFlightFlow.update { it - 1 }
            }
        }
        val runner = PluginRunner(fake, { Locale("en", "US") })
        val call = async { runner.search(hostile, SearchQuery("parallel-12")) }

        withTimeout(5_000) {
            inFlightFlow.first { it == 8 }
            assertEquals(8, maxInFlight.get())
            while (!call.isCompleted) {
                gates.poll()?.complete(Unit)
                yield()
            }
            val result = assertIs<Answer.Ok<ItemList>>(call.await())
            assertEquals("ok-12", result.value.items.single().title)
        }
        assertEquals(12, fake.requests.size)
        assertEquals(8, maxInFlight.get())
    }

    @Test
    fun `fetch response over 4 MB fails with blocked`() = runBlocking {
        val fake = FakeHttp()
        val big = ByteArray(4 * 1024 * 1024 + 1024) { 'a'.code.toByte() }
        fake.routeBytes("https://hostile.example/huge", big)
        val runner = PluginRunner(fake, { Locale("en", "US") })

        val caught =
            assertIs<Answer.Ok<ItemList>>(runner.search(hostile, SearchQuery("huge-fetch")))
        assertEquals("blocked", caught.value.items.single().title)

        val uncaught = runner.search(hostile, SearchQuery("huge-fetch-uncaught"))
        assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), uncaught)
    }

    @Test
    fun `an answer of 4 MB can be read as JSON, whatever its alphabet`() =
        runBlocking<Unit> {
            val entry = """{"id":1234567,"title":"\u6f22 a title of some thirty letters"}"""
            val count = 4 * 1024 * 1024 / (entry.encodeToByteArray().size + 1) - 1
            val fake = FakeHttp {
                FakeReply.text(List(count) { entry }.joinToString(",", "[", "]"))
            }
            val body =
                """async search(q, host) {
                const all = JSON.parse((await host.fetch("https://big.example/")).body);
                return { items: [{ id: "1", universe: "music", kind: "track", title: "" + all.length }] }; }"""
            val plugin = Plugin("big", makePluginJs("big", body = body), listOf("big.example"))
            val answer = PluginRunner(fake, { Locale("en", "US") }).search(plugin, SearchQuery("x"))
            assertEquals("$count", assertIs<Answer.Ok<ItemList>>(answer).value.items.single().title)
        }

    @Test
    fun `the thread that asks does none of the work`() =
        runBlocking<Unit> {
            val name = "asking thread"
            val workers = ConcurrentLinkedQueue<String>()
            val fake = FakeHttp {
                workers += Thread.currentThread().name
                FakeReply.text("ok")
            }
            val body =
                "async search(q, host) { await host.fetch('https://a.example/'); return { items: [] }; }"
            val plugin = Plugin("a", makePluginJs("a", body = body), listOf("a.example"))
            Executors.newSingleThreadExecutor { Thread(it, name) }
                .asCoroutineDispatcher()
                .use { asking ->
                    withContext(asking) {
                        PluginRunner(fake, { Locale("en", "US") }).search(plugin, SearchQuery("x"))
                    }
                }
            assertFalse(workers.single().startsWith(name), workers.single())
        }

    @Test
    fun `an answer over 2 MB is refused, whatever memory the script has`() =
        runBlocking<Unit> {
            val roomy = Limits(memoryBytes = 64L * 1024 * 1024)
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, roomy)
            val body =
                "async search({ text }) { return { items: [], x: 'a'.repeat(Number(text)) }; }"
            val plugin = Plugin("big", makePluginJs("big", body = body), listOf("big.example"))
            assertIs<Answer.Ok<*>>(runner.search(plugin, SearchQuery("2000000")))
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(plugin, SearchQuery("2100000")),
            )
        }

    @Test
    fun `log cuts lines at 500 chars, keeps 50 per call and 200 oldest-first across the app`() =
        runBlocking {
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })
            assertIs<Answer.Ok<*>>(runner.search(hostile, SearchQuery("spam-log")))
            val firstBatch = runner.log
            assertEquals(50, firstBatch.size)
            assertTrue(firstBatch.all { it.length <= 500 })
            assertTrue("a".repeat(100) in firstBatch.first())
            assertFalse("a".repeat(501) in firstBatch.first())
            assertTrue("line-49" in firstBatch.last())
            assertTrue(firstBatch.none { "line-50" in it })

            val loggerCode =
                makePluginJs(
                    id = "logger",
                    hosts = listOf("logger.example"),
                    body =
                        """
                        async search({ text }, host) {
                          for (let i = 0; i < 50; i++) host.log("info", text + "-" + i);
                          return { items: [] };
                        }
                        """
                            .trimIndent(),
                )
            val logger = Plugin("logger", loggerCode, listOf("logger.example"))
            for (batch in 2..5) {
                assertIs<Answer.Ok<*>>(runner.search(logger, SearchQuery("b$batch")))
            }
            val logs = runner.log
            assertEquals(200, logs.size)
            assertTrue("b2-0" in logs.first(), logs.first())
            assertTrue("b5-49" in logs.last(), logs.last())
        }
}
