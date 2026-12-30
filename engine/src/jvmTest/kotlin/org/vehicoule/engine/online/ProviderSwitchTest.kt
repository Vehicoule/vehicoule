package org.vehicoule.engine.online

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.loadProvider

/** Rule 12: background rematching after provider changes, offline, rate-limit, and tap priority. */
class ProviderSwitchTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun track(id: String, title: String) =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = title,
            creators = listOf(Creator("Ana Ferreira")),
            durationMs = 188_000L,
        )

    @Test
    fun `rule 12 - whole library survives north to south to none with likes, lists, history, progress and IDs unchanged`() =
        runBlocking {
            routeNorthOpen(env.http)
            env.run { sound ->
                install(loadProvider("north"))

                // Gather every north track and a film for progress tracking.
                val t1 = searchDone("Lumiere").list.items.single { it.title == "Lumière" }
                val t2 =
                    searchDone("Harbour Lights").list.items.single { it.title == "Harbour Lights" }
                val t3 =
                    searchDone("Harbour Lights").list.items.single {
                        it.title == "Harbour Lights (Live)"
                    }
                val t4 = searchDone("帰り道").list.items.single { it.title == "帰り道" }
                val t5 =
                    searchDone("Only in the North").list.items.single {
                        it.title == "Only in the North"
                    }
                val film =
                    searchDone("Lighthouse", Universe.VIDEO).list.items.single {
                        it.kind == Kind.FILM
                    }

                val allTracks = listOf(t1, t2, t3, t4, t5)
                library.save(allTracks, true)
                library.like(t1, true)
                library.like(t4, true)
                val listId = library.createList(Universe.MUSIC, "Coast", listOf(t1, t2, t3, t4, t5))
                val initialEntries = library.entries(listId).awaitFirst { it.size == 5 }

                // Record a real play in history for t2 (30 s heard).
                assertEquals(Status.PLAYING, playAndAwaitSettled(t2).status)
                val t2Load = sound.loads.last().load
                for (step in 1..16) {
                    env.clock += 2_000L
                    sound.emit(SoundEvent.Moved(t2Load, 0, step * 2_000L, true))
                }
                val initialHistory =
                    library.history(Universe.MUSIC).awaitFirst {
                        it.any { p -> p.item.id == t2.id }
                    }

                // Record partial progress for the film (tracksProgress is true for films).
                assertEquals(Status.PLAYING, playAndAwaitSettled(film).status)
                val filmLoad = sound.loads.last().load
                env.clock += 6_000L
                sound.emit(SoundEvent.Moved(filmLoad, 0, 1_000_000L, true))
                player.pause()
                val initialMarks = library.marks.awaitFirst { film.id in it.progress }
                val initialProgress = initialMarks.progress[film.id]

                // Switch provider: remove north, install south -> background rematch finds t1, t2,
                // t4.
                plugins.remove("north")
                library.marks.awaitFirst { allTracks.all { t -> t.id in it.unavailable } }
                install(loadProvider("south"))

                val afterSouth =
                    library.marks.awaitFirst(timeoutMs = 10_000) {
                        t1.id !in it.unavailable &&
                            t2.id !in it.unavailable &&
                            t4.id !in it.unavailable
                    }
                // Live version (t3) and North-only (t5) must stay unavailable: no wrong SURE!
                assertTrue(t3.id in afterSouth.unavailable)
                assertTrue(t5.id in afterSouth.unavailable)

                // Matched items play through south while keeping their original IDs.
                assertEquals(Status.PLAYING, playAndAwaitSettled(t1).status)
                assertEquals("https://south.example/77.mp3", sound.loads.last().media.location)
                assertEquals(Status.PLAYING, playAndAwaitSettled(t2).status)
                assertEquals("https://south.example/78.mp3", sound.loads.last().media.location)
                assertEquals(Status.PLAYING, playAndAwaitSettled(t4).status)
                assertEquals("https://south.example/80.mp3", sound.loads.last().media.location)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(t3).problem)

                // Likes, saved, lists, history, progress and IDs are all untouched.
                assertEquals(setOf(t1.id, t4.id), afterSouth.liked)
                assertEquals(allTracks.map { it.id }.toSet(), afterSouth.saved)
                assertEquals(
                    initialEntries.map { it.id to it.item.id },
                    library.entries(listId).first().map { it.id to it.item.id },
                )
                assertEquals(
                    initialHistory.map { it.item.id },
                    library.history(Universe.MUSIC).first().map { it.item.id },
                )
                assertEquals(initialProgress, afterSouth.progress[film.id])

                // Remove south -> no provider left -> everything unavailable, all user data stays.
                plugins.remove("south")
                val afterNone =
                    library.marks.awaitFirst { allTracks.all { t -> t.id in it.unavailable } }
                assertEquals(setOf(t1.id, t4.id), afterNone.liked)
                assertEquals(allTracks.map { it.id }.toSet(), afterNone.saved)
                assertEquals(
                    initialEntries.map { it.id to it.item.id },
                    library.entries(listId).first().map { it.id to it.item.id },
                )
                assertEquals(
                    initialHistory.map { it.item.id },
                    library.history(Universe.MUSIC).first().map { it.item.id },
                )
                assertEquals(initialProgress, afterNone.progress[film.id])
            }
        }

    @Test
    fun `rule 12 - background rematch runs one item at a time and triggers on update, enable, disable and start`() =
        runBlocking {
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)
            var foundNow = false
            env.http.routeMethod("bg", "search") { body ->
                val cur = active.incrementAndGet()
                maxActive.accumulateAndGet(cur, ::maxOf)
                try {
                    val text = body["arg"]!!.jsonObject["text"]!!.jsonPrimitive.content
                    if (!foundNow) FakeReply.text("""{"items":[]}""")
                    else
                        FakeReply.text(
                            """{"items":[{"id":"id-$text","universe":"music","kind":"track","title":"$text","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
                        )
                } finally {
                    active.decrementAndGet()
                }
            }
            env.http.routeMethod("bg", "open") {
                FakeReply.text(openAudioJson("https://bg.example/a.mp3"))
            }

            val items = listOf(track("bg1", "One"), track("bg2", "Two"), track("bg3", "Three"))
            env.run {
                library.save(items, true)
                // Add plugin while empty -> searches one at a time.
                install(bridgePluginJs("bg", version = 1))
                // Update plugin when items are now available -> rematch triggers and finds all 3.
                foundNow = true
                install(bridgePluginJs("bg", version = 2))
                library.marks.awaitFirst { m -> items.all { it.id !in m.unavailable } }
                assertEquals(
                    1,
                    maxActive.get(),
                    "background rematch must process one item at a time",
                )

                // Disable and re-enable triggers rematch for newly added unopenable item.
                plugins.enable("bg", false)
                val fourth = track("bg4", "Four")
                library.save(listOf(fourth), true)
                library.marks.awaitFirst { fourth.id in it.unavailable }
                plugins.enable("bg", true)
                library.marks.awaitFirst { fourth.id !in it.unavailable }
            }

            // Rematch runs once at startup for an unopenable saved item left from before.
            val fifth = track("bg5", "Five")
            env.network.connection.value = Connection.NONE
            env.run {
                library.save(listOf(fifth), true)
                library.marks.awaitFirst { fifth.id in it.unavailable }
            }
            env.network.connection.value = Connection.FREE
            env.run {
                library.marks.awaitFirst { fifth.id !in it.unavailable }
            }
        }

    @Test
    fun `rule 12 - stops when offline, resumes when online, and waits on rate_limited`() =
        runBlocking {
            val attempts = AtomicInteger(0)
            env.http.routeMethod("slow", "search") {
                if (attempts.incrementAndGet() == 1) {
                    FakeReply.text("1000", status = 429)
                } else {
                    FakeReply.text(
                        """{"items":[{"id":"s1","universe":"music","kind":"track","title":"Harbour Lights","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
                    )
                }
            }
            env.http.routeMethod("slow", "open") {
                FakeReply.text(openAudioJson("https://slow.example/s1.mp3"))
            }

            env.network.connection.value = Connection.NONE
            env.run {
                val item = track("off-1", "Harbour Lights")
                library.save(listOf(item), true)
                install(bridgePluginJs("slow"))

                // Offline: background rematch must not call the plugin.
                assertEquals(0, attempts.get())

                // Back online: hits 429 once, waits for retryAfterMs, then succeeds.
                env.network.connection.value = Connection.FREE
                library.marks.awaitFirst(timeoutMs = 10_000) { item.id !in it.unavailable }
                assertTrue(attempts.get() >= 2)
            }
        }

    @Test
    fun `rule 12 - foreground tap always goes before background rematch`() = runBlocking {
        val fg1Started = CompletableDeferred<Unit>()
        val fg2Started = CompletableDeferred<Unit>()
        val releaseFg = CompletableDeferred<Unit>()
        val bgEntered = CompletableDeferred<Unit>()

        env.http.routeMethod("fg1", "search") {
            fg1Started.complete(Unit)
            releaseFg.await()
            FakeReply.text("""{"items":[]}""")
        }
        env.http.routeMethod("fg2", "search") {
            fg2Started.complete(Unit)
            releaseFg.await()
            FakeReply.text("""{"items":[]}""")
        }
        env.http.routeMethod("fg3", "search") {
            FakeReply.text(
                """{"items":[{"id":"t1","universe":"music","kind":"track","title":"Tap Now","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
            )
        }
        env.http.routeMethod("fg3", "open") {
            FakeReply.text(openAudioJson("https://fg3.example/t1.mp3"))
        }
        env.http.routeMethod("bg", "search") {
            bgEntered.complete(Unit)
            FakeReply.text(
                """{"items":[{"id":"b1","universe":"music","kind":"track","title":"Rematch Later","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
            )
        }
        env.http.routeMethod("bg", "open") {
            FakeReply.text(openAudioJson("https://bg.example/b1.mp3"))
        }

        env.run {
            install(bridgePluginJs("fg1", methods = listOf("search")))
            install(bridgePluginJs("fg2", methods = listOf("search")))
            install(bridgePluginJs("fg3", methods = listOf("search", "open")))
            val bgItem = track("bg-wait", "Rematch Later")
            library.save(listOf(bgItem), true)
            // Keep fg3 disabled during searchDone so only fg1 and fg2 take slots.
            plugins.enable("fg3", false)

            val searchJob = async { searchDone("anything") }
            withTimeout(AWAIT_MS) {
                fg1Started.await()
                fg2Started.await()
            }

            // Install bg while 2 foreground calls occupy max - 1 slots: background rematch must
            // wait.
            install(bridgePluginJs("bg"))
            plugins.enable("fg3", true)
            plugins.order(listOf("fg3", "fg1", "fg2", "bg"))
            val tapItem = track("tap-now", "Tap Now")
            assertEquals(Status.PLAYING, playAndAwaitSettled(tapItem).status)
            assertTrue(
                !bgEntered.isCompleted,
                "background rematch must not take the last foreground slot",
            )

            releaseFg.complete(Unit)
            assertEquals(emptyList(), searchJob.await().problems)
            library.marks.awaitFirst { bgItem.id !in it.unavailable }
            assertTrue(bgEntered.isCompleted)
        }
    }
}
