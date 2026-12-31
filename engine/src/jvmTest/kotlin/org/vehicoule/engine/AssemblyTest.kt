package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Item
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.makePluginJs

/** The parts together, as the app uses them. */
class AssemblyTest {
    private val folder: File = Files.createTempDirectory("vehicoule-engine").toFile()
    private val http = FakeHttp()
    private val folders = FakeFolders()

    private suspend fun run(block: suspend LocalEngine.(FakeSound) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sound = FakeSound(autoStart = true)
        val engine = localEngine(folder, device(sound), scope)
        engine.restored()
        engine.block(sound)
        engine.flush()
        scope.coroutineContext.job.cancelAndJoin()
    }

    private fun device(sound: Sound) =
        Device(http, FakeNetwork(), folders, DiskFiles(File(folder, "downloads")), sound)

    private suspend fun LocalEngine.install(code: String) {
        val read = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(code.encodeToByteArray()))
        assertEquals(Answer.Ok(Unit), plugins.install(read.value))
    }

    private suspend fun LocalEngine.search(text: String) =
        online.search(text, Universe.MUSIC).first { !it.loading }

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    @Test
    fun `what a part starts never overtakes the one who starts it`() = runBlocking {
        val errors = CopyOnWriteArrayList<Throwable>()
        val starter = Thread.currentThread()
        // What is launched gets a good head start on the engine being put together.
        val slow =
            object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    Dispatchers.Default.dispatch(context, block)
                    if (Thread.currentThread() === starter) Thread.sleep(100)
                }
            }
        val scope =
            CoroutineScope(
                SupervisorJob() + slow + CoroutineExceptionHandler { _, error -> errors += error },
            )
        val engine = localEngine(folder, device(FakeSound()), scope)
        engine.restored()
        // Behind everything the downloads do when they start.
        engine.downloads.remove(emptySet())
        scope.coroutineContext.job.cancelAndJoin()
        assertEquals(emptyList(), errors.toList())
    }

    @Test
    fun `a file plays, and the next start finds the queue and the place again`() = runBlocking {
        folders.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
        folders.put("/m", "2.mp3", Tags("Two", durationMs = 100_000))
        run { sound ->
            library.addFolder("/m", "Music")
            val items = library.shelf(Shelf.SAVED, Universe.MUSIC).first { it.size == 2 }
            player.play(items, startAt = 1)
            assertTrue(sound.awaitLoads(1).single().media.location.startsWith("/m/"))
            player.state.first { it.status == Status.PLAYING }
            player.seek(42_000)
            player.state.first { it.clock.positionMs == 42_000L }
        }
        run { sound ->
            assertEquals(Status.PAUSED, player.state.value.status)
            assertEquals(1, player.queue.value.current)
            player.resume()
            // The clock really runs here.
            assertTrue(sound.awaitLoads(1).single().startMs in 42_000L..43_000L)
        }
    }

    @Test
    fun `a track found by a plugin plays through that plugin, now and after a restart`() =
        runBlocking {
            lateinit var found: Item
            run { sound ->
                install(plugin("north", "https://north.example/a.webm"))
                install(makePluginJs("broken", body = "async search() { throw new Error('x'); }"))
                val answer = search("song")
                assertEquals(
                    listOf(PluginProblem("broken", Problem.PLUGIN_FAILED)),
                    answer.problems,
                )
                found = answer.list.items.single()
                player.play(listOf(found))
                val media = sound.awaitLoads(1).single().media
                assertEquals("https://north.example/a.webm", media.location)
                assertEquals("audio/webm", media.mime)
                assertEquals(mapOf("X-Key" to "1"), media.headers)
                // The bytes only go through the hosts the user accepted.
                val elsewhere = runCatching { media.http!!.send(Request("https://other.example/")) }
                assertEquals(
                    HttpFailed.Reason.BLOCKED,
                    assertIs<HttpFailed>(elsewhere.exceptionOrNull()).reason,
                )
            }
            run { sound ->
                player.resume()
                assertEquals(
                    "https://north.example/a.webm",
                    sound.awaitLoads(1).single().media.location,
                )
                plugins.remove("north")
                player.play(listOf(found))
                player.state.first { it.problem == Problem.NOT_FOUND }
            }
        }

    private fun plugin(id: String, address: String) =
        makePluginJs(
            id,
            methods = listOf("search", "open"),
            body =
                """
                async search({ text }) {
                  return { items: [{ id: "7", universe: "music", kind: "track", title: text }] };
                },
                async open({ id }) {
                  if (id !== "7") throw Object.assign(new Error(), { code: "not_found" });
                  return { files: [
                    { url: "https://$id.example/v.mp4", mime: "video/mp4", role: "media", bitrate: 900 },
                    { url: "https://$id.example/low.webm", mime: "audio/webm", role: "audio", bitrate: 64 },
                    { url: "$address", mime: "audio/webm", role: "audio", bitrate: 160,
                      headers: { "X-Key": "1" } },
                  ] };
                },
                """
                    .trimIndent(),
        )
}
