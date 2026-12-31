package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.playback.SoundCall
import org.vehicoule.engine.plugins.FakeReply

/** Changing the plugin list can interrupt discovery or open, but cannot take back playing audio. */
class PluginChangeTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private suspend fun LocalEngine.withdraw(remove: Boolean) {
        if (remove) plugins.remove("old") else plugins.enable("old", false)
    }

    private fun result(id: String) =
        FakeReply.text(
            """{"items":[{"id":"$id","universe":"music","kind":"track","title":"Beryl Crossing","creators":[{"name":"Ana Ferreira"}],"durationMs":200000}]}""",
        )

    @Test fun `remove while opening tries the next plugin immediately`() = interrupted(true, "open")

    @Test
    fun `disable while opening tries the next plugin immediately`() = interrupted(false, "open")

    @Test fun `remove during discovery discards the late match`() = interrupted(true, "search")

    @Test fun `disable during discovery discards the late match`() = interrupted(false, "search")

    private fun interrupted(remove: Boolean, method: String) = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        suspend fun hold() {
            entered.complete(Unit)
            try {
                release.await()
            } finally {
                finished.complete(Unit)
            }
        }
        env.http.routeMethod("old", "search") { body ->
            if (method == "search" && "like" in body.getValue("arg").jsonObject) hold()
            result("slow")
        }
        env.http.routeMethod("old", "open") {
            if (method == "open") hold()
            FakeReply.text(openAudioJson("https://old.example/late.mp3"))
        }
        env.http.routeMethod("spare", "search") { result("fast") }
        val fallback = "https://spare.example/next.mp3"
        env.http.routeMethod("spare", "open") { FakeReply.text(openAudioJson(fallback)) }

        env.run { sound ->
            install(bridgePluginJs("old"))
            val original = searchDone("Beryl").list.items.single()
            install(bridgePluginJs("spare"))
            plugins.order(listOf("old", "spare"))
            // An existing source exercises open directly. A separate library ID requires discovery.
            val wanted =
                if (method == "open") original
                else sampleTrack("Beryl Crossing").copy(id = ItemId("wanted"))
            player.play(listOf(wanted))
            try {
                withTimeout(AWAIT_MS) {
                    entered.await()
                    assertEquals(Status.LOADING, player.state.value.status)
                    withdraw(remove)
                    player.state.awaitFirst {
                        it.status == Status.PLAYING && it.current?.item?.id == wanted.id
                    }
                }
                assertEquals(fallback, sound.loads.single().media.location)
            } finally {
                release.complete(Unit)
            }
            withTimeout(AWAIT_MS) { finished.await() }
            flush()
            assertEquals(listOf(fallback), sound.loads.map { it.media.location })
            assertEquals(1, env.http.callsTo("https://spare.example/open").size)
            if (method == "search") {
                assertTrue(env.http.callsTo("https://old.example/open").isEmpty())
                if (remove) install(bridgePluginJs("old")) else plugins.enable("old", true)
                plugins.order(listOf("old", "spare"))
                // A stored late match would project this result onto wanted.id.
                val old = searchDone("Beryl").list.items.first()
                assertEquals(original.id, old.id)
                assertEquals("old", old.source?.plugin)
            }
            assertEquals(wanted.id, player.state.value.current?.item?.id)
            assertEquals(Status.PLAYING, player.state.value.status)
            assertEquals(listOf(fallback), sound.loads.map { it.media.location })
        }
    }

    @Test fun `remove keeps playing an already opened track`() = uninterrupted(true)

    @Test fun `disable keeps playing an already opened track`() = uninterrupted(false)

    @Test
    fun `a plugin that only finds does not make a track available`() = runBlocking {
        env.http.routeMethod("old", "search") { result("found") }
        env.run {
            install(bridgePluginJs("old", methods = listOf("search")))
            val item = searchDone("Beryl").list.items.single()
            library.like(item, true)
            assertTrue(item.id in library.marks.awaitFirst { item.id in it.liked }.unavailable)
            install(bridgePluginJs("old", version = 2))
            library.marks.awaitFirst { item.id !in it.unavailable }
        }
    }

    private fun uninterrupted(remove: Boolean) = runBlocking {
        env.http.routeMethod("old", "search") { result("playing") }
        env.http.routeMethod("old", "open") {
            FakeReply.text(openAudioJson("https://old.example/current.mp3"))
        }
        env.run { sound ->
            install(bridgePluginJs("old"))
            val item = searchDone("Beryl").list.items.single()
            library.like(item, true)
            val state = playAndAwaitSettled(item)
            assertEquals(Status.PLAYING, state.status)
            val load = sound.loads.single()
            withdraw(remove)
            library.marks.awaitFirst { item.id in it.unavailable }
            flush()
            // The very same load must still accept position updates after the change.
            sound.emit(SoundEvent.Moved(load.load, 0, 4_000L, true))
            val continuing = player.state.awaitFirst { it.clock.positionMs == 4_000L }
            assertEquals(state.current?.id, continuing.current?.id)
            assertEquals(Status.PLAYING, continuing.status)
            assertEquals(listOf(load), sound.loads)
            assertTrue(sound.calls.value.none { it is SoundCall.Pause || it is SoundCall.Stop })
        }
    }

    @Test
    fun `removing or disabling a hanging lyrics plugin moves on to the next plugin immediately`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            env.http.routeMethod("slow", "lyrics") {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            env.http.routeMethod("fast", "lyrics") {
                FakeReply.text(
                    """[{"title":"Harbour Lights","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Fast words"}]""",
                )
            }

            env.run {
                install(bridgePluginJs("slow", methods = listOf("lyrics")))
                install(bridgePluginJs("fast", methods = listOf("lyrics")))
                plugins.order(listOf("slow", "fast"))
                val pending =
                    this@runBlocking.async { online.lyrics(sampleTrack("Harbour Lights")) }
                withTimeout(AWAIT_MS) { started.await() }
                plugins.remove("slow")
                val result = withTimeout(AWAIT_MS) { pending.await() }
                assertEquals(Answer.Ok(Lyrics.Plain("Fast words")), result)
            }
        }

    @Test
    fun `removing or disabling a hanging browse plugin ends page loading without stale rows or error`() =
        runBlocking {
            var hang = false
            val started = CompletableDeferred<Unit>()
            env.http.routeMethod("stale", "browse") {
                if (hang) {
                    started.complete(Unit)
                    awaitCancellation()
                }
                FakeReply.text("""{"rows":[{"title":"Stale Row","items":[]}]}""")
            }
            env.http.routeMethod("good", "browse") {
                FakeReply.text("""{"rows":[{"title":"Good Row","items":[]}]}""")
            }

            env.run {
                install(bridgePluginJs("stale", methods = listOf("browse")))
                install(bridgePluginJs("good", methods = listOf("browse")))
                // Warm cache for stale, then expire it so stale rows show while refreshing.
                online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                env.clock += 11 * MINUTE_MS
                hang = true
                val pending =
                    this@runBlocking.async {
                        online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                    }
                withTimeout(AWAIT_MS) { started.await() }
                plugins.enable("stale", false)
                val page = withTimeout(AWAIT_MS) { pending.await() }
                assertEquals(listOf("Good Row"), page.rows.map { it.title })
                assertTrue(page.problems.isEmpty(), "unexpected problems: ${page.problems}")
            }
        }

    @Test
    fun `removing or updating a hanging search plugin ends search immediately without error`() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            env.http.routeMethod("hang", "search") {
                started.complete(Unit)
                awaitCancellation()
            }
            env.http.routeMethod("ok", "search") {
                FakeReply.text(
                    """{"items":[{"id":"o1","universe":"music","kind":"track","title":"Beryl Crossing","creators":[{"name":"Ana Ferreira"}],"durationMs":200000}]}""",
                )
            }

            env.run {
                install(bridgePluginJs("hang", version = 1, methods = listOf("search")))
                install(bridgePluginJs("ok", methods = listOf("search")))
                val pending = this@runBlocking.async { searchDone("Beryl") }
                withTimeout(AWAIT_MS) { started.await() }
                install(bridgePluginJs("hang", version = 2, methods = listOf("search")))
                val found = withTimeout(AWAIT_MS) { pending.await() }
                assertEquals(listOf("Beryl Crossing"), found.list.items.map { it.title })
                assertTrue(found.problems.isEmpty(), "unexpected problems: ${found.problems}")
            }
        }

    @Test
    fun `removing a hanging plugin interrupts details pagination immediately`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val albumJson =
            """{"id":"a1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":2}"""
        env.http.routeMethod("paged", "details") { body ->
            if (body["arg"]?.toString()?.contains("p2") == true) {
                started.complete(Unit)
                awaitCancellation()
            }
            FakeReply.text(
                """{"item":$albumJson,"content":{"items":[{"id":"t1","universe":"music","kind":"track","title":"One","creators":[{"name":"Ana Ferreira"}],"durationMs":200000}],"next":"p2"}}""",
            )
        }

        env.run {
            install(bridgePluginJs("paged", methods = listOf("details")))
            val album = sampleAlbum("Low Tide", count = 2).copy(source = Source("paged", "a1"))
            val first = library.details(album).awaitFirst { !it.loading }
            val next = checkNotNull(first.content.next)
            val pending = this@runBlocking.async { online.more(next) }
            withTimeout(AWAIT_MS) { started.await() }
            plugins.remove("paged")
            val result = withTimeout(AWAIT_MS) { pending.await() }
            assertEquals(Answer.Failed(Problem.NOT_FOUND), result)
        }
    }
}
