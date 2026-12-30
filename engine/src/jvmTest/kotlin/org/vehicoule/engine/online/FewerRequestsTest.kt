package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Request
import org.vehicoule.engine.downloads.Pace
import org.vehicoule.engine.downloads.Response
import org.vehicoule.engine.downloads.downloadsTest
import org.vehicoule.engine.downloads.item
import org.vehicoule.engine.downloads.original
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.SearchQuery
import org.vehicoule.engine.plugins.makePluginJs
import org.vehicoule.engine.plugins.restMs

/** What keeps a server from taking us for a robot. */
@OptIn(ExperimentalCoroutinesApi::class)
class FewerRequestsTest {
    private val env = OnlineHarness()
    private var opens = 0
    private var expiresAt: Long? = env.clock + 6 * 3_600_000

    @AfterTest fun clean() = env.close()

    private fun withSong(block: suspend LocalEngine.(FakeSound, Item) -> Unit) = runBlocking {
        val song =
            """{"id":"a1","universe":"music","kind":"track","title":"Lanterns","durationMs":180000}"""
        env.http.routeMethod("alpha", "search") { FakeReply.text("""{"items":[$song]}""") }
        env.http.routeMethod("alpha", "open") {
            opens++
            val file =
                """{"url":"https://alpha.example/$opens.mp3","mime":"audio/mpeg","role":"audio"}"""
            FakeReply.text("""{"files":[$file],"expiresAt":$expiresAt}""")
        }
        env.run { sound ->
            install(bridgePluginJs("alpha"))
            block(sound, searchDone("lanterns").list.items.single())
        }
    }

    private suspend fun LocalEngine.address(sound: FakeSound, item: Item): String {
        playAndAwaitSettled(item)
        return sound.loads.last().media.location.substringAfterLast('/')
    }

    @Test
    fun `a song played again keeps its address until it could end before the song`() =
        withSong { sound, song ->
            assertEquals("1.mp3", address(sound, song))
            assertEquals("1.mp3", address(sound, song))
            env.clock = checkNotNull(expiresAt) - 180_000
            expiresAt = env.clock + 6 * 3_600_000
            assertEquals("2.mp3", address(sound, song))
            assertEquals("2.mp3", address(sound, song))
        }

    @Test
    fun `an address without a date is asked for again`() {
        expiresAt = null
        withSong { sound, song ->
            assertEquals("1.mp3", address(sound, song))
            assertEquals("2.mp3", address(sound, song))
        }
    }

    @Test
    fun `an address that its server refuses is not given again`() = withSong { sound, song ->
        assertEquals("1.mp3", address(sound, song))
        env.http.routeText("https://alpha.example/1.mp3", "", 403)
        val http = checkNotNull(sound.loads.last().media.http)
        http.send(Request("https://alpha.example/1.mp3")).close()
        assertEquals("2.mp3", address(sound, song))
    }

    @Test
    fun `a cover that is missing does not cost the song its address`() = withSong { sound, song ->
        assertEquals("1.mp3", address(sound, song))
        env.http.routeText("https://alpha.example/cover.jpg", "", 404)
        val http = checkNotNull(sound.loads.last().media.http)
        http.send(Request("https://alpha.example/cover.jpg")).close()
        assertEquals("1.mp3", address(sound, song))
    }

    @Test
    fun `a download that failed asks for another address`() = downloadsTest {
        val song = item()
        server.expiresAt = now + DAY_MS
        // As when the network changed and the address belongs to the one before.
        server.respond = {
            if ("ticket=1" in it.request.url) throw HttpFailed(HttpFailed.Reason.FAILED)
            Response(original(it.key))
        }
        downloads.start(song)
        done(song.id)
        assertEquals(2, server.opens.size)
    }

    @Test
    fun `an address dies with the version of the plugin that gave it`() = withSong { sound, song ->
        assertEquals("1.mp3", address(sound, song))
        install(bridgePluginJs("alpha", version = 2))
        assertEquals("2.mp3", address(sound, song))
    }

    @Test
    fun `items start 3 s apart, at once after a quiet moment, even if the clock goes back`() =
        runTest {
            var shift = 0L
            val pace = Pace { currentTime + shift }
            val turns = List(3) { async { pace.awaitTurn().let { currentTime } } }.awaitAll()
            assertEquals(listOf(0L, 3_000L, 6_000L), turns)
            delay(5_000)
            pace.awaitTurn()
            assertEquals(11_000, currentTime)
            shift = -DAY_MS
            pace.awaitTurn()
            assertEquals(14_000, currentTime)
        }

    @Test
    fun `four downloads take at least 9 s`() = downloadsTest {
        val songs = List(4) { item("song$it") }
        val start = now
        for (song in songs) downloads.start(song)
        for (song in songs) done(song.id)
        assertTrue(now - start >= 9_000, "${now - start}")
    }

    @Test
    fun `a rest doubles at each refusal in a row, and never passes 10 minutes`() {
        assertEquals(
            listOf(30L, 60L, 120L, 240L, 480L, 600L, 600L),
            (1..7).map { restMs(null, it) / 1_000 },
        )
        assertEquals(600_000, restMs(null, Int.MAX_VALUE))
        assertEquals(1_000, restMs(-5, 1))
        assertEquals(600_000, restMs(Long.MAX_VALUE, 3))
    }

    /** Refused while [refused], in the order the calls were let go. */
    private class Refusing {
        val clock = TestTimeSource()
        val gates = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
        var refused = true
        var slow = false
        val http = FakeHttp {
            if (slow) CompletableDeferred<Unit>().also(gates::trySend).await()
            FakeReply.text("", if (refused) 429 else 200)
        }
        private val runner = PluginRunner(http, { Locale("en", "US") }, clock = clock)
        private val hosts = listOf("alpha.example")
        private val body =
            """
            async search(_, host) {
              const { status } = await host.fetch("https://alpha.example/q");
              if (status === 429) throw { code: "rate_limited" };
              return { items: [] };
            }
            """
        private val plugin =
            Plugin("alpha", makePluginJs("alpha", hosts = hosts, body = body), hosts)

        suspend fun ask() = runner.search(plugin, SearchQuery("a"))

        /** How long the plugin now rests: nothing is asked before. */
        suspend fun restsFor(rest: Duration) {
            val before = http.requests.size
            clock += rest - 1.milliseconds
            assertEquals(Answer.Failed(Problem.TOO_MANY_REQUESTS), ask())
            assertEquals(before, http.requests.size)
            clock += 1.milliseconds
        }
    }

    @Test
    fun `each refusal in a row rests longer, and an answer starts over`() = runBlocking {
        with(Refusing()) {
            for (rest in listOf(30, 60, 120)) {
                ask()
                restsFor(rest.seconds)
            }
            refused = false
            assertTrue(ask() is Answer.Ok)
            refused = true
            ask()
            restsFor(30.seconds)
        }
    }

    @Test
    fun `two calls refused together count once, even when one is told much later`() = runBlocking {
        with(Refusing()) {
            slow = true
            val calls = List(2) { async(Dispatchers.Default) { ask() } }
            val (first, second) = List(2) { gates.receive() }
            clock += 1.seconds
            first.complete(Unit)
            select { for (call in calls) call.onAwait {} }
            clock += 40.seconds
            second.complete(Unit)
            calls.awaitAll()
            slow = false
            restsFor(30.seconds)
            ask()
            restsFor(60.seconds)
        }
    }
}
