package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import org.vehicoule.api.ItemId
import org.vehicoule.api.Status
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
}
