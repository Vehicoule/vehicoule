package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.Tags
import org.vehicoule.engine.playback.SoundCall
import org.vehicoule.engine.plugins.FakeReply

/** The library knows a file, but the disk does not give it any more. */
class UnreadableFileTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    @Test
    fun `a file that is gone is played by a plugin that has the song`() = runBlocking {
        env.folders.put(
            "/local",
            "harbour.mp3",
            Tags(title = "Harbour Lights", artist = "Ana Ferreira", durationMs = 188_000L),
        )
        env.http.routeMethod("alpha", "search") {
            FakeReply.text(
                """{"items":[{"id":"a1","universe":"music","kind":"track","title":"Harbour Lights","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
            )
        }
        env.http.routeMethod("alpha", "open") {
            FakeReply.text(openAudioJson("https://alpha.example/a1.mp3"))
        }
        env.run { sound ->
            library.addFolder("/local", "Local")
            val song =
                library.shelf(Shelf.SAVED, Universe.MUSIC).awaitFirst { it.size == 1 }.single()
            // Deleted since the last scan.
            sound.onCall = { call ->
                if (call is SoundCall.Load && call.media.location.startsWith("/local/"))
                    sound.emit(SoundEvent.Failed(call.load, Problem.NOT_FOUND, false))
            }
            // Without a plugin that has it, the problem is the one of the file.
            player.play(listOf(song))
            player.state.awaitFirst {
                it.status == Status.PAUSED && it.problem == Problem.NOT_FOUND
            }

            install(bridgePluginJs("alpha"))
            player.play(listOf(song))
            sound.calls.awaitFirst {
                sound.loads.last().media.location == "https://alpha.example/a1.mp3"
            }
            player.state.awaitFirst { it.status == Status.PLAYING && it.problem == null }
        }
    }
}
