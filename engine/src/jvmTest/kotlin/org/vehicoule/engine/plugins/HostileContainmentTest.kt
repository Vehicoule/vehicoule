package org.vehicoule.engine.plugins

import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.vehicoule.api.Answer
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Limits
import org.vehicoule.engine.Request

/** What a plugin can do that no interrupt, and no limit inside QuickJS, stops. */
class HostileContainmentTest {
    // QuickJS looks at its interrupt neither inside this built-in nor before 10,000 turns of a
    // loop.
    // Some ten seconds, not for ever: the thread must come back to the other tests.
    private val deaf = "Array.prototype.includes.call({ length: 900000000 }, 1)"
    private val limits = Limits(computeMs = 300, totalMs = 600)
    private val good = Plugin("good", makePluginJs("good"), listOf("good.example"))

    private fun plugin(id: String, body: String) =
        Plugin(
            id,
            makePluginJs(id, body = "async search(q, host) { $body }"),
            listOf("$id.example"),
        )

    /** On its own: when the promise is broken, the test fails instead of hanging. */
    private fun <T> apart(block: suspend () -> T): Deferred<T> =
        CoroutineScope(Dispatchers.IO).async { block() }

    @Test
    fun `a built-in that hears no interrupt holds neither the call nor the three places`() =
        runBlocking<Unit> {
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, limits)
            val calls =
                List(3) { i -> apart { runner.search(plugin("deaf$i", deaf), SearchQuery("x")) } }
            for (call in calls) {
                val answer = withTimeoutOrNull(3_000) { call.await() }
                assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), answer, "still running")
            }
            val other = apart { runner.search(good, SearchQuery("x")) }
            assertIs<Answer.Ok<*>>(withTimeoutOrNull(2_000) { other.await() })
        }

    @Test
    fun `a plugin that got stuck is not run again`() =
        runBlocking<Unit> {
            val fake = FakeHttp { FakeReply.text("ok") }
            val runner = PluginRunner(fake, { Locale("en", "US") }, limits)
            val stuck = plugin("deaf", """await host.fetch("https://deaf.example/"); $deaf""")
            val first = apart { runner.search(stuck, SearchQuery("x")) }
            assertNotNull(withTimeoutOrNull(3_000) { first.await() }, "still running")
            delay(1_000)
            val second = apart { runner.search(stuck, SearchQuery("x")) }
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                withTimeoutOrNull(300) { second.await() },
            )
            assertEquals(1, fake.requests.size)
        }

    @Test
    fun `an immediate retry cannot start a second stuck worker`() =
        runBlocking<Unit> {
            val fake = FakeHttp { FakeReply.text("ok") }
            val runner = PluginRunner(fake, { Locale("en", "US") }, limits)
            val stuck = plugin("deaf", """await host.fetch("https://deaf.example/"); $deaf""")
            val first = apart { runner.search(stuck, SearchQuery("x")) }
            assertNotNull(withTimeoutOrNull(3_000) { first.await() }, "still running")
            val second = apart { runner.search(stuck, SearchQuery("x")) }
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                withTimeoutOrNull(300) { second.await() },
            )
            assertEquals(1, fake.requests.size)
        }

    @Test
    fun `a cancelled search can be repeated as soon as its script stops`() =
        runBlocking<Unit> {
            val started = CompletableDeferred<Unit>()
            val fake = FakeHttp {
                if (started.complete(Unit)) awaitCancellation()
                FakeReply.text("ok")
            }
            val runner = PluginRunner(fake, { Locale("en", "US") })
            val search =
                plugin(
                    "slow",
                    """await host.fetch("https://slow.example/"); return { items: [] };""",
                )
            val first = apart { runner.search(search, SearchQuery("x")) }
            assertNotNull(withTimeoutOrNull(3_000) { started.await() })
            first.cancelAndJoin()
            assertIs<Answer.Ok<*>>(
                withTimeoutOrNull(1_000) { runner.search(search, SearchQuery("y")) },
            )
            assertEquals(2, fake.requests.size)
        }

    @Test
    fun `a cancelled search slow to stop keeps its plugin out only until it ends`() =
        runBlocking<Unit> {
            // More than the 500 ms after which it counts as lost.
            val slow = "Array.prototype.includes.call({ length: 150000000 }, 1)"
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, Limits())
            val body = "if (q.text === 'x') $slow; return { items: [] };"
            val search = plugin("slow", body)
            val first = apart { runner.search(search, SearchQuery("x")) }
            delay(200)
            first.cancelAndJoin()
            val failed = Answer.Failed(Problem.PLUGIN_FAILED)
            assertEquals(failed, runner.search(search, SearchQuery("y")))
            assertNotNull(
                withTimeoutOrNull(20_000) {
                    while (runner.search(search, SearchQuery("y")) == failed) delay(50)
                },
                "still out",
            )
        }

    @Test
    fun `one that went over its time stays out, even cancelled before we gave up on it`() =
        runBlocking<Unit> {
            // Ends by itself after the 500 ms, and well before the end of this test.
            val slow = "Array.prototype.includes.call({ length: 150000000 }, 1)"
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, limits)
            val body = "if (q.text === 'x') $slow; return { items: [] };"
            val search = plugin("slow", body)
            val first = apart { runner.search(search, SearchQuery("x")) }
            delay(limits.computeMs + 250)
            first.cancelAndJoin()
            delay(5_000)
            assertEquals(
                Answer.Failed(Problem.PLUGIN_FAILED),
                runner.search(search, SearchQuery("y")),
            )
        }

    @Test
    fun `cancelling leaves at once even when the script hears no interrupt`() =
        runBlocking<Unit> {
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, Limits())
            val call = apart { runner.search(plugin("deaf", deaf), SearchQuery("x")) }
            delay(500)
            assertNotNull(withTimeoutOrNull(1_000) { call.cancelAndJoin() }, "still running")
        }

    @Test
    fun `a script that hears nothing is left at the computing limit, not at the total one`() =
        runBlocking<Unit> {
            val patient = Limits(computeMs = 300, totalMs = 9_000)
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, patient)
            val call = apart { runner.search(plugin("deaf", deaf), SearchQuery("x")) }
            assertNotNull(withTimeoutOrNull(3_000) { call.await() }, "still running")
        }

    @Test
    fun `code that got stuck while starting is not started again`() =
        runBlocking<Unit> {
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, limits)
            suspend fun manifest() = apart { runner.manifest(deaf) ?: "none" }
            assertEquals("none", withTimeoutOrNull(3_000) { manifest().await() })
            // At once, then when its thread is known to be lost.
            assertEquals("none", withTimeoutOrNull(300) { manifest().await() })
            delay(1_000)
            assertEquals("none", withTimeoutOrNull(300) { manifest().await() })
        }

    @Test
    fun `reading the manifest of a stuck plugin ends too`() =
        runBlocking<Unit> {
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") }, limits)
            val call = apart { runner.manifest(deaf) ?: "none" }
            assertEquals("none", withTimeoutOrNull(3_000) { call.await() })
        }

    @Test
    fun `what one call downloads is limited in total`() =
        runBlocking<Unit> {
            val read = AtomicLong()
            val chunk = ByteArray(1024 * 1024) { 'a'.code.toByte() }
            val fake = FakeHttp {
                FakeReply(
                    onRead = { i ->
                        if (i < 4) chunk.also { read.addAndGet(it.size.toLong()) } else null
                    },
                )
            }
            val greedy =
                plugin(
                    "greedy",
                    """
                await Promise.all(Array.from({ length: 64 }, () =>
                  host.fetch("https://greedy.example/").catch(() => 0)));
                return { items: [] };
                """,
                )
            PluginRunner(fake, { Locale("en", "US") }).search(greedy, SearchQuery("x"))
            assertTrue(read.get() <= 32L * 1024 * 1024, "${read.get() shr 20} MB")
        }

    @Test
    fun `what one call has waiting to be sent is limited in total`() =
        runBlocking<Unit> {
            val sent = AtomicLong()
            val fake = FakeHttp {
                sent.addAndGet(it.body?.size?.toLong() ?: 0)
                awaitCancellation()
            }
            val body =
                """const s = "a".repeat(4000000); await Promise.all(Array.from({ length: 64 }, () => host.fetch("https://up.example/", { method: "POST", body: s })));"""
            PluginRunner(fake, { Locale("en", "US") }, Limits(totalMs = 2_000))
                .search(plugin("up", body), SearchQuery("x"))
            assertTrue(sent.get() <= 16L * 1024 * 1024, "${sent.get() shr 20} MB")
        }

    @Test
    fun `whatever goes through is read by OkHttp as an accepted host`() =
        runBlocking<Unit> {
            val seeds =
                listOf(
                    "https://ok.example/a",
                    "https://a.wild.example:443/",
                    "HTTPS://OK.EXAMPLE./a",
                    "https://ok.example@evil.test/",
                    "https://evil.test#ok.example",
                    "https:///evil.test",
                    "https://ok.example\\@evil.test",
                    "https://ok\u3002example/",
                    "//evil.test/",
                    "/a/..//evil.test",
                    "https:evil.test",
                    "https://evilwild.example/",
                    "https://2130706433/",
                    "https://[::1]/",
                )
            val bits =
                listOf(
                    "/",
                    "\\",
                    "@",
                    ":",
                    "?",
                    "#",
                    "%2f",
                    ".",
                    "..",
                    "//",
                    "443",
                    " ",
                    "\t",
                    "\u3002",
                    "\uff0f",
                    "evil.test",
                    "ok.example",
                    "https://",
                )
            val random = Random(7)
            repeat(30_000) { n ->
                val url = StringBuilder(seeds.random(random))
                repeat(n % 5) { url.insert(random.nextInt(url.length + 1), bits.random(random)) }
                val redirect = random.nextBoolean()
                val fake = FakeHttp()
                fake.fallback = {
                    if (redirect && fake.requests.size == 1) {
                        FakeReply.text("", 302, mapOf("Location" to url.toString()))
                    } else FakeReply.text("ok")
                }
                val first = if (redirect) "https://ok.example/dir/page?q" else url.toString()
                try {
                    GuardedHttp(fake, listOf("ok.example", "*.wild.example")).send(Request(first))
                } catch (_: HttpFailed) {}
                for (sent in fake.requests) {
                    val read = sent.url.toHttpUrlOrNull() ?: continue
                    val host = read.host.trimEnd('.')
                    assertTrue(
                        host == "ok.example" || host.endsWith(".wild.example"),
                        "$url -> $host",
                    )
                    assertTrue(read.isHttps && read.port == 443, sent.url)
                }
            }
        }

    private val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })
    private val names =
        listOf("java.lang.OutOfMemoryError", "java.util.concurrent.CancellationException")

    private fun throwing(name: String) =
        makePluginJs("sly") + "\nconst e = new Error('x'); e.name = '$name'; throw e;"

    @Test
    fun `code that throws a Java error while it is read is only not a plugin`() =
        runBlocking<Unit> {
            for (name in names) {
                val given: Any? = runCatching { runner.manifest(throwing(name)) }.getOrElse { it }
                assertEquals(null, given, name)
            }
        }

    @Test
    fun `code that throws a Java error when it is asked has failed`() =
        runBlocking<Unit> {
            for (name in names) {
                val plugin = Plugin("sly", throwing(name), listOf("sly.example"))
                val given: Any? = runCatching {
                    runner.search(plugin, SearchQuery("x"))
                }
                    .getOrElse { it }
                assertEquals<Any?>(Answer.Failed(Problem.PLUGIN_FAILED), given, name)
            }
        }

    @Test
    fun `the value that the code ends with is never read`() =
        runBlocking<Unit> {
            // Reading the only element says so, without filling the memory of the test.
            val last = "Object.defineProperty([0], 0, { get() { throw new Error('read'); } });"
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })
            assertNotNull(
                runner.manifest(makePluginJs("sly") + "\n" + last),
                "the last value of the code was turned into Kotlin",
            )
        }
}
