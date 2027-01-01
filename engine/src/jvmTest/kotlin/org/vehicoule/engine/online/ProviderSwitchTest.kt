package org.vehicoule.engine.online

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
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
import org.vehicoule.api.Marks
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.library.readProgress
import org.vehicoule.engine.makeList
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
                // No other mark can rescue a missing history, like or list scan.
                library.save(listOf(t3, t5), true)
                library.like(t1, true)
                val listId = library.makeList(Universe.MUSIC, "Coast", listOf(t4, t3, t4))
                val initialEntries = library.entries(listId).awaitFirst { it.size == 3 }
                assertEquals(listOf(t4.id, t3.id, t4.id), initialEntries.map { it.item.id })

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
                player.seek(1_000_000L)
                player.state.awaitFirst { it.clock.positionMs == 1_000_000L }
                player.pause()
                player.state.awaitFirst { it.status == Status.PAUSED }
                flush()
                // The seek and the pause both write it: the marks may still show the first.
                val written = env.database.use { readProgress() }
                val initialMarks = library.marks.awaitFirst { it.progress == written }
                // The clock runs between the seek and the pause: up to a second more.
                val reached = initialMarks.progress.getValue(film.id) * 6_420_000f
                assertTrue(reached in 999_999f..1_001_000f, "$reached ms")
                assertEquals(setOf(t1.id), initialMarks.liked)
                assertEquals(setOf(t1.id, t3.id, t5.id), initialMarks.saved)

                suspend fun assertLibrary(marks: Marks) {
                    assertEquals(initialMarks.liked, marks.liked)
                    assertEquals(initialMarks.saved, marks.saved)
                    assertEquals(initialMarks.progress, marks.progress)
                    assertEquals(listId, library.lists(Universe.MUSIC).first().single().id)
                    assertEquals(
                        initialEntries.map { it.id to it.item.id },
                        library.entries(listId).first().map { it.id to it.item.id },
                    )
                    assertEquals(
                        initialHistory.map { it.item.id to it.atMs },
                        library.history(Universe.MUSIC).first().map { it.item.id to it.atMs },
                    )
                }

                // Switch provider: remove north, install south -> background rematch finds t1, t2,
                // t4.
                plugins.remove("north")
                assertLibrary(
                    library.marks.awaitFirst { marks ->
                        (allTracks + film).all { it.id in marks.unavailable }
                    },
                )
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

                assertLibrary(afterSouth)
                // South knows no films. A video plugin must find this one by progress alone.
                env.http.routeMethod("cinema", "search") {
                    FakeReply.text(
                        """{"items":[{"id":"f2","universe":"video","kind":"film","title":"${film.title}","year":1998}]}""",
                    )
                }
                install(bridgePluginJs("cinema", universes = listOf("video")))
                assertLibrary(library.marks.awaitFirst { film.id !in it.unavailable })
                assertEquals(
                    film.title,
                    env.http
                        .callsTo("https://cinema.example/search")
                        .single()
                        .bodyJson()
                        .likeTitle(),
                )
                plugins.remove("cinema")
                assertLibrary(library.marks.awaitFirst { film.id in it.unavailable })

                // Matched items play through south while keeping their original IDs.
                assertEquals(Status.PLAYING, playAndAwaitSettled(t1).status)
                assertEquals("https://south.example/77.mp3", sound.loads.last().media.location)
                assertEquals(Status.PLAYING, playAndAwaitSettled(t2).status)
                assertEquals("https://south.example/78.mp3", sound.loads.last().media.location)
                assertEquals(Status.PLAYING, playAndAwaitSettled(t4).status)
                assertEquals("https://south.example/80.mp3", sound.loads.last().media.location)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(t3).problem)

                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(t5).problem)
                plugins.remove("south")
                assertLibrary(
                    library.marks.awaitFirst { marks ->
                        (allTracks + film).all { it.id in marks.unavailable }
                    },
                )
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(t1).problem)
            }
        }

    @Test
    fun `rule 12 - one background search at a time on install, disable, enable and restart`() =
        runBlocking {
            val active = AtomicInteger()
            val maximum = AtomicInteger()
            val firstStarted = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val items = listOf(track("bg1", "One"), track("bg2", "Two"), track("bg3", "Three"))
            env.http.routeMethod("bg", "search") { body ->
                val title = body.likeTitle()
                maximum.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                try {
                    firstStarted.complete(Unit)
                    proceed.await()
                    found(title)
                } finally {
                    active.decrementAndGet()
                }
            }

            env.run {
                library.save(items, true)
                library.marks.awaitFirst { marks -> items.all { it.id in marks.unavailable } }
                install(bridgePluginJs("bg"))
                withTimeout(AWAIT_MS) { firstStarted.await() }
                // While the first search is suspended a tap on the same plugin can still open.
                env.http.routeMethod("bg", "open") {
                    FakeReply.text(openAudioJson("https://bg.example/tap.mp3"))
                }
                val tap = track("tap", "Distant Bell").copy(source = Source("bg", "bell"))
                try {
                    assertEquals(Status.PLAYING, playAndAwaitSettled(tap).status)
                } finally {
                    proceed.complete(Unit)
                }
                library.marks.awaitFirst { marks -> items.none { it.id in marks.unavailable } }
                assertEquals(1, maximum.get())
                assertEquals(
                    items.map { it.title }.sorted(),
                    env.http
                        .callsTo("https://bg.example/search")
                        .map { it.bodyJson().likeTitle() }
                        .sorted(),
                )

                plugins.enable("bg", false)
                val fourth = track("bg4", "Four")
                library.save(listOf(fourth), true)
                library.marks.awaitFirst { fourth.id in it.unavailable }
                plugins.enable("bg", true)
                library.marks.awaitFirst { fourth.id !in it.unavailable }
                assertTrue(
                    env.http.callsTo("https://bg.example/search").any {
                        it.bodyJson().likeTitle() == fourth.title
                    },
                )
            }

            val fifth = track("bg5", "Five")
            env.network.connection.value = Connection.NONE
            env.run {
                library.save(listOf(fifth), true)
                library.marks.awaitFirst { fifth.id in it.unavailable }
            }
            env.network.connection.value = Connection.FREE
            env.run {
                library.marks.awaitFirst { fifth.id in it.saved && fifth.id !in it.unavailable }
                assertEquals(
                    1,
                    env.http.callsTo("https://bg.example/search").count {
                        it.bodyJson().likeTitle() == fifth.title
                    },
                )
            }
        }

    private fun found(title: String) =
        FakeReply.text(
            """{"items":[{"id":"id-$title","universe":"music","kind":"track","title":"$title","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
        )

    @Test
    fun `rule 12 - disabling or removing the only source starts a search without a tap`() =
        runBlocking {
            val disabledSearch = CompletableDeferred<Unit>()
            val removedSearch = CompletableDeferred<Unit>()
            val finishDisabled = CompletableDeferred<Unit>()
            val finishRemoved = CompletableDeferred<Unit>()
            val disabled = track("disabled", "Fog Bell").copy(source = Source("old", "d"))
            val removed = track("removed", "Drift Bell").copy(source = Source("old", "r"))
            env.http.routeMethod("backup", "search") { body ->
                val title = body.likeTitle()
                if (title == disabled.title) {
                    disabledSearch.complete(Unit)
                    finishDisabled.await()
                }
                if (title == removed.title) {
                    removedSearch.complete(Unit)
                    finishRemoved.await()
                }
                found(title)
            }
            env.run {
                install(bridgePluginJs("old"))
                install(bridgePluginJs("backup"))
                library.like(disabled, true)
                library.marks.awaitFirst {
                    disabled.id in it.liked && disabled.id !in it.unavailable
                }
                assertTrue(!disabledSearch.isCompleted)
                plugins.enable("old", false)
                library.marks.awaitFirst { disabled.id in it.unavailable }
                withTimeout(AWAIT_MS) { disabledSearch.await() }
                finishDisabled.complete(Unit)
                library.marks.awaitFirst { disabled.id !in it.unavailable }
                plugins.enable("old", true)
                library.like(removed, true)
                library.marks.awaitFirst { removed.id in it.liked && removed.id !in it.unavailable }
                assertTrue(!removedSearch.isCompleted)
                plugins.remove("old")
                library.marks.awaitFirst { removed.id in it.unavailable }
                withTimeout(AWAIT_MS) { removedSearch.await() }
                finishRemoved.complete(Unit)
                library.marks.awaitFirst {
                    removed.id !in it.unavailable && disabled.id !in it.unavailable
                }
            }
        }

    @Test
    fun `rule 12 - stops offline, resumes online, and respects retryAfterMs`() = runBlocking {
        val attempts = AtomicInteger()
        val first = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        val retry = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        val offlineCalls = AtomicInteger()
        env.http.routeMethod("slow", "search") { body ->
            if (env.network.connection.value == Connection.NONE) offlineCalls.incrementAndGet()
            if (attempts.incrementAndGet() == 1) {
                first.complete(TimeSource.Monotonic.markNow())
                FakeReply.text("1100", status = 429)
            } else {
                retry.complete(TimeSource.Monotonic.markNow())
                found(body.likeTitle())
            }
        }
        env.network.connection.value = Connection.NONE
        env.run {
            val item = track("off-1", "Harbour Lights")
            library.save(listOf(item), true)
            library.marks.awaitFirst { item.id in it.unavailable }
            install(bridgePluginJs("slow"))
            // Let the engine process plugin and database changes while still offline.
            install(bridgePluginJs("quiet", methods = listOf("lyrics")))
            plugins.enable("quiet", false)
            flush()
            assertEquals(0, attempts.get())
            env.network.connection.value = Connection.FREE
            withTimeout(AWAIT_MS) { first.await() }
            library.marks.awaitFirst(timeoutMs = 10_000) { item.id !in it.unavailable }
            assertEquals(0, offlineCalls.get())
            assertTrue(withTimeout(AWAIT_MS) { retry.await() - first.await() } >= 1100.milliseconds)
        }
    }

    @Test
    fun `rule 12 - a tap uses the last slot before pending background work`() = runBlocking {
        val fg1Started = CompletableDeferred<Unit>()
        val fg2Started = CompletableDeferred<Unit>()
        val releaseFg = CompletableDeferred<Unit>()
        val bgEntered = CompletableDeferred<Unit>()
        env.http.routeMethod("fg1", "search") {
            fg1Started.complete(Unit)
            releaseFg.await()
            FakeReply.text("""{"items":[]}""")
        }
        env.http.routeMethod("fg2", "browse") {
            fg2Started.complete(Unit)
            releaseFg.await()
            FakeReply.text("""{"rows":[]}""")
        }
        env.http.routeMethod("bg", "search") { body ->
            bgEntered.complete(Unit)
            found(body.likeTitle())
        }
        env.http.routeMethod("bg", "open") { body ->
            val id = body.getValue("arg").jsonObject.getValue("id").jsonPrimitive.content
            FakeReply.text(openAudioJson("https://bg.example/$id.mp3"))
        }

        env.run { sound ->
            install(bridgePluginJs("fg1", methods = listOf("search")))
            install(bridgePluginJs("fg2", methods = listOf("browse")))
            val bgItem = track("bg-wait", "Rematch Later")
            library.save(listOf(bgItem), true)
            library.marks.awaitFirst { bgItem.id in it.unavailable }
            val searchJob = async { searchDone("anything") }
            val pageJob = async {
                online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
            }
            try {
                withTimeout(AWAIT_MS) {
                    fg1Started.await()
                    fg2Started.await()
                }
                install(bridgePluginJs("bg"))
                val tap = track("tap-now", "Tap Now").copy(source = Source("bg", "bell"))
                assertEquals(Status.PLAYING, playAndAwaitSettled(tap).status)
                assertEquals("https://bg.example/bell.mp3", sound.loads.single().media.location)
                assertTrue(!bgEntered.isCompleted)
            } finally {
                releaseFg.complete(Unit)
            }
            assertEquals(emptyList(), searchJob.await().problems)
            assertEquals(emptyList(), pageJob.await().problems)
            withTimeout(AWAIT_MS) { bgEntered.await() }
            library.marks.awaitFirst { bgItem.id !in it.unavailable }
            assertEquals(
                bgItem.title,
                env.http.callsTo("https://bg.example/search").single().bodyJson().likeTitle(),
            )
        }
    }
}
