package org.vehicoule.engine.plugins

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.vehicoule.api.Answer
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Limits

class PluginErrorsAndSchedulingTest {
    private val hostile = Plugin("hostile", loadProvider("hostile"), listOf("hostile.example"))

    @Test
    fun `fetch failure codes offline, timeout, and blocked pass unchanged through the plugin`() =
        runBlocking {
            val fake = FakeHttp()
            val code =
                makePluginJs(
                    id = "pass",
                    hosts = listOf("pass.example"),
                    body =
                        """
                        async search({ text }, host) {
                          try {
                            await host.fetch("https://pass.example/" + text);
                          } catch (e) {
                            if (e.code !== text) throw new Error("unexpected " + e.code);
                            throw e;
                          }
                          return { items: [] };
                        }
                        """
                            .trimIndent(),
                )
            val plugin = Plugin("pass", code, listOf("pass.example"))
            fake.routeFailure("https://pass.example/offline", HttpFailed.Reason.OFFLINE)
            fake.routeFailure("https://pass.example/timeout", HttpFailed.Reason.TIMEOUT)
            fake.routeFailure("https://pass.example/blocked", HttpFailed.Reason.BLOCKED)

            val runner = PluginRunner(fake, { Locale("en", "US") })
            assertEquals(
                Answer.Failed(Problem.OFFLINE),
                runner.search(plugin, SearchQuery("offline")),
            )
            assertEquals(
                Answer.Failed(Problem.UNAVAILABLE),
                runner.search(plugin, SearchQuery("timeout")),
            )
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(plugin, SearchQuery("blocked")),
            )
        }

    @Test
    fun `plugin cannot forge offline, timeout, or blocked without a matching fetch failure`() =
        runBlocking {
            val fake = FakeHttp()
            fake.routeFailure("https://hostile.example/timeout", HttpFailed.Reason.TIMEOUT)
            val runner = PluginRunner(fake, { Locale("en", "US") })

            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(hostile, SearchQuery("forge-offline")),
            )
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(hostile, SearchQuery("forge-timeout")),
            )
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(hostile, SearchQuery("forge-blocked")),
            )
            // Even when a fetch failed with timeout, throwing offline is still forged.
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(hostile, SearchQuery("swap-timeout-to-offline")),
            )
        }

    @Test
    fun `maps contract error codes, unexpected exceptions, wrong shapes, and missing methods to Answer`() =
        runBlocking {
            val code =
                makePluginJs(
                    id = "errors",
                    hosts = listOf("errors.example"),
                    body =
                        """
                        async search({ text }) {
                          if (text === "not_found") throw Object.assign(new Error(), { code: "not_found" });
                          if (text === "unavailable") throw Object.assign(new Error(), { code: "unavailable" });
                          if (text === "changed") throw Object.assign(new Error(), { code: "changed" });
                          if (text === "plain") throw new Error("boom");
                          if (text === "string") throw "oops";
                          if (text === "null") return null;
                          if (text === "number") return 42;
                          if (text === "bad-shape") return { items: "not-an-array" };
                          return { items: [] };
                        }
                        """
                            .trimIndent(),
                )
            val plugin = Plugin("errors", code, listOf("errors.example"))
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })

            assertEquals(
                Answer.Failed(Problem.NOT_FOUND),
                runner.search(plugin, SearchQuery("not_found")),
            )
            assertEquals(
                Answer.Failed(Problem.UNAVAILABLE),
                runner.search(plugin, SearchQuery("unavailable")),
            )
            for (bad in listOf("changed", "plain", "string", "null", "number", "bad-shape")) {
                assertEquals(
                    Answer.Failed(Problem.PLUGIN_FAILED),
                    runner.search(plugin, SearchQuery(bad)),
                    bad,
                )
            }
            val south = Plugin("south", loadProvider("south"), listOf("south.example"))
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.browse(south, At.Home, Universe.MUSIC),
            )
        }

    @Test
    fun `rate_limited blocks further calls to that plugin until retryAfterMs while other plugins keep working`() =
        runBlocking {
            val calls = AtomicInteger(0)
            val fake = FakeHttp {
                if (calls.incrementAndGet() == 1) FakeReply.text("", status = 429)
                else FakeReply.text("recovered", status = 200)
            }
            val alphaCode =
                makePluginJs(
                    id = "alpha",
                    hosts = listOf("alpha.example"),
                    body =
                        """
                        async search(_q, host) {
                          const r = await host.fetch("https://alpha.example/q");
                          if (r.status === 429) throw Object.assign(new Error(), { code: "rate_limited", retryAfterMs: 1000 });
                          return { items: [{ id: "1", universe: "music", kind: "track", title: r.body }] };
                        }
                        """
                            .trimIndent(),
                )
            val alpha = Plugin("alpha", alphaCode, listOf("alpha.example"))
            val south = Plugin("south", loadProvider("south"), listOf("south.example"))
            val runner = PluginRunner(fake, { Locale("en", "US") })

            val started = TimeSource.Monotonic.markNow()
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(alpha, SearchQuery("x")),
            )
            assertEquals(1, fake.requests.size)

            // Immediate retry answers TOO_MANY_REQUESTS at once without calling the network.
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(alpha, SearchQuery("x")),
            )
            assertEquals(1, fake.requests.size)

            // Another plugin keeps working.
            assertIs<Answer.Ok<*>>(runner.search(south, SearchQuery("lumiere")))

            // After retryAfterMs (1 s), alpha can run again.
            val recovered =
                withTimeout(4_000) {
                    while (true) {
                        val answer = runner.search(alpha, SearchQuery("x"))
                        if (answer is Answer.Ok) return@withTimeout answer
                        assertEquals(Answer.Failed(Problem.TOO_MANY_REQUESTS), answer)
                        delay(50)
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
            assertTrue(started.elapsedNow().inWholeMilliseconds >= 800)
            assertEquals("recovered", recovered.value.items.single().title)
            assertEquals(2, fake.requests.size)
        }

    @Test
    fun `rate_limited clamps retryAfterMs below 1 s and applies default when absent`() =
        runBlocking {
            val fake = FakeHttp { FakeReply.text("", status = 429) }
            fun rlPlugin(id: String, extra: String) =
                Plugin(
                    id,
                    makePluginJs(
                        id = id,
                        hosts = listOf("$id.example"),
                        body =
                            """
                        async search(_q, host) {
                          await host.fetch("https://$id.example/q");
                          throw Object.assign(new Error(), { code: "rate_limited"$extra });
                        }
                        """
                                .trimIndent(),
                    ),
                    listOf("$id.example"),
                )

            val runner = PluginRunner(fake, { Locale("en", "US") })
            val tiny = rlPlugin("tiny", ", retryAfterMs: 10")
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(tiny, SearchQuery("a")),
            )
            // 10 ms is clamped up to at least 1 s, so after 150 ms it is still blocked.
            delay(150)
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(tiny, SearchQuery("a")),
            )
            assertEquals(1, fake.requests.count { it.url.contains("tiny.example") })

            val absent = rlPlugin("absent", "")
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(absent, SearchQuery("a")),
            )
            assertEquals(
                Answer.Failed(Problem.TOO_MANY_REQUESTS),
                runner.search(absent, SearchQuery("a")),
            )
            assertEquals(1, fake.requests.count { it.url.contains("absent.example") })
        }

    @Test
    fun `runs at most 3 scripts at once`() = runBlocking {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val inFlightFlow = MutableStateFlow(0)
        val gates = ConcurrentLinkedQueue<CompletableDeferred<Unit>>()

        val fake = FakeHttp {
            val now = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(now, ::maxOf)
            inFlightFlow.value = now
            val gate = CompletableDeferred<Unit>()
            gates += gate
            try {
                gate.await()
                FakeReply.text("ok")
            } finally {
                inFlightFlow.value = inFlight.decrementAndGet()
            }
        }
        val code =
            makePluginJs(
                id = "gate",
                hosts = listOf("gate.example"),
                body =
                    """
                    async search({ text }, host) {
                      await host.fetch("https://gate.example/" + text);
                      return { items: [] };
                    }
                    """
                        .trimIndent(),
            )
        val plugins = (1..5).map { Plugin("gate$it", code, listOf("gate.example")) }
        val runner = PluginRunner(fake, { Locale("en", "US") })

        val jobs = plugins.map { async { runner.search(it, SearchQuery(it.id)) } }
        withTimeout(5_000) {
            inFlightFlow.first { it == 3 }
            assertEquals(3, maxInFlight.get())
            while (fake.requests.size < 5) {
                gates.poll()?.complete(Unit)
                yield()
            }
            while (true) {
                val gate = gates.poll() ?: break
                gate.complete(Unit)
            }
            assertTrue(jobs.awaitAll().all { it is Answer.Ok })
        }
        assertEquals(3, maxInFlight.get())
    }

    @Test
    fun `background calls never use the last free slot and foreground calls go first`() =
        runBlocking {
            val arrived = MutableStateFlow(emptyList<String>())
            val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
            val gateLock = Any()

            val fake = FakeHttp { req ->
                val gate = CompletableDeferred<Unit>()
                synchronized(gateLock) { gates[req.url] = gate }
                arrived.update { it + req.url }
                gate.await()
                FakeReply.text("ok")
            }
            val code =
                makePluginJs(
                    id = "prio",
                    hosts = listOf("prio.example"),
                    body =
                        """
                        async search({ text }, host) {
                          await host.fetch("https://prio.example/" + text);
                          return { items: [] };
                        }
                        """
                            .trimIndent(),
                )
            fun plugin(id: String) = Plugin(id, code, listOf("prio.example"))
            val runner = PluginRunner(fake, { Locale("en", "US") })

            fun release(path: String) =
                synchronized(gateLock) { checkNotNull(gates["https://prio.example/$path"]) }
                    .complete(Unit)

            // 3 background calls start, but only 2 may run; a foreground call takes slot 3.
            val bg1 = async { runner.search(plugin("bg1"), SearchQuery("bg1"), background = true) }
            val bg2 = async { runner.search(plugin("bg2"), SearchQuery("bg2"), background = true) }
            val bg3 = async { runner.search(plugin("bg3"), SearchQuery("bg3"), background = true) }
            withTimeout(5_000) {
                arrived.first { it.size == 2 }
                val fg1 = async {
                    runner.search(plugin("fg1"), SearchQuery("fg1"), background = false)
                }
                arrived.first { "https://prio.example/fg1" in it }
                assertEquals(2, arrived.value.count { "/bg" in it })
                release("fg1")
                assertIs<Answer.Ok<*>>(fg1.await())
                val runningBgs =
                    arrived.value.filter { "/bg" in it }.map { it.substringAfterLast('/') }
                release(runningBgs.first())
                arrived.first { list -> list.count { "/bg" in it } == 3 }
                for (name in listOf("bg1", "bg2", "bg3")) {
                    synchronized(gateLock) { gates["https://prio.example/$name"] }?.complete(Unit)
                }
                assertTrue(listOf(bg1, bg2, bg3).awaitAll().all { it is Answer.Ok })
            }

            // With all 3 slots full, queued foreground calls enter ahead of a waiting background
            // call.
            arrived.value = emptyList()
            val h1 = async { runner.search(plugin("h1"), SearchQuery("h1"), background = false) }
            val h2 = async { runner.search(plugin("h2"), SearchQuery("h2"), background = false) }
            val h3 = async { runner.search(plugin("h3"), SearchQuery("h3"), background = false) }
            withTimeout(5_000) {
                arrived.first { it.size == 3 }
                val bgWait =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runner.search(plugin("bg-wait"), SearchQuery("bg-wait"), background = true)
                    }
                repeat(5) { yield() }
                val fgNext1 =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runner.search(
                            plugin("fg-next-1"),
                            SearchQuery("fg-next-1"),
                            background = false,
                        )
                    }
                val fgNext2 =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runner.search(
                            plugin("fg-next-2"),
                            SearchQuery("fg-next-2"),
                            background = false,
                        )
                    }
                release("h1")
                release("h2")
                val seen = arrived.first { it.size >= 5 }
                assertTrue("https://prio.example/fg-next-1" in seen, "$seen")
                assertTrue("https://prio.example/fg-next-2" in seen, "$seen")
                assertFalse("https://prio.example/bg-wait" in seen, "$seen")
                release("h3")
                release("fg-next-1")
                release("fg-next-2")
                arrived.first { "https://prio.example/bg-wait" in it }
                release("bg-wait")
                assertTrue(
                    listOf(h1, h2, h3, fgNext1, fgNext2, bgWait).awaitAll().all { it is Answer.Ok },
                )
            }
        }

    @Test
    fun `cancelling the caller stops a running script and its in-flight request at once`() =
        runBlocking {
            val enteredLoop = CompletableDeferred<Unit>()
            val enteredFetch = CompletableDeferred<Unit>()
            val fetchCancelled = AtomicBoolean(false)

            val fake = FakeHttp()
            fake.route("https://hostile.example/signal") {
                enteredLoop.complete(Unit)
                FakeReply.text("go")
            }
            fake.route("https://hostile.example/slow") {
                enteredFetch.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    fetchCancelled.set(true)
                }
            }
            // Long limits so cancellation, not the timeout, must stop the calls.
            val runner =
                PluginRunner(
                    fake,
                    { Locale("en", "US") },
                    Limits(computeMs = 15_000, totalMs = 30_000),
                )

            val loopJob = launch { runner.search(hostile, SearchQuery("loop-after-fetch")) }
            withTimeout(5_000) {
                enteredLoop.await()
                loopJob.cancelAndJoin()
            }

            val fetchJob = launch { runner.search(hostile, SearchQuery("slow-fetch")) }
            withTimeout(5_000) {
                enteredFetch.await()
                fetchJob.cancelAndJoin()
            }
            assertTrue(fetchCancelled.get())

            // Cancelled calls must have released their concurrency slots.
            val south = Plugin("south", loadProvider("south"), listOf("south.example"))
            assertEquals(
                3,
                (1..3)
                    .map { async { runner.open(south, "77", Kind.TRACK) } }
                    .awaitAll()
                    .count {
                        it is Answer.Ok
                    },
            )
        }
}
