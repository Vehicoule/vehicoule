package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Request
import org.vehicoule.engine.downloads.Pace
import org.vehicoule.engine.downloads.downloadsTest
import org.vehicoule.engine.downloads.item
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
    fun `a list of downloads keeps that pace`() = downloadsTest {
        val songs = List(4) { item("song$it") }
        val start = now
        for (song in songs) downloads.start(song)
        for (song in songs) done(song.id)
        // The scripts run in real time, so the server cannot tell when each one asked.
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

    @Test
    fun `a second refusal rests longer, and an answer starts over`() = runBlocking {
        var status = 429
        val http = FakeHttp { FakeReply.text("", status) }
        val runner = PluginRunner(http, { Locale("en", "US") })
        val body =
            """
            async search(_, host) {
              const { status } = await host.fetch("https://alpha.example/q");
              if (status === 429) throw { code: "rate_limited", retryAfterMs: 1000 };
              return { items: [] };
            }
            """
        val hosts = listOf("alpha.example")
        val plugin = Plugin("alpha", makePluginJs("alpha", hosts = hosts, body = body), hosts)
        suspend fun ask() = runner.search(plugin, SearchQuery("a"))
        val refused = Answer.Failed(Problem.TOO_MANY_REQUESTS)

        assertEquals(refused, ask())
        delay(1_100)
        assertEquals(refused, ask())
        assertEquals(2, http.requests.size)
        // The first rest was 1 s; this one is 2.
        delay(1_100)
        assertEquals(refused, ask())
        assertEquals(2, http.requests.size)
        status = 200
        delay(1_100)
        assertTrue(ask() is Answer.Ok)
        status = 429
        assertEquals(refused, ask())
        delay(1_100)
        assertEquals(refused, ask())
        assertEquals(5, http.requests.size)
    }
}
