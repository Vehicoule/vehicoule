package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Codes
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Tags
import org.vehicoule.engine.plugins.FakeReply

/** Rules 8, 9 and 10: opening order, matching on open, unmatched memory, and failure policy. */
class OpeningAndUnmatchedTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun wantedTrack(
        id: String,
        title: String = "Harbour Lights",
        isrc: String? = null,
    ) = sampleTrack(title, ms = 188_000L, codes = Codes(isrc = isrc)).copy(id = ItemId(id))

    private fun trackJson(
        id: String,
        title: String = "Harbour Lights",
        creator: String = "Ana Ferreira",
        durationMs: Long = 188_000L,
    ) =
        """{"id":"$id","universe":"music","kind":"track","title":"$title","creators":[{"name":"$creator"}],"durationMs":$durationMs}"""

    @Test
    fun `rule 8 - local file wins over plugins and enabled plugins follow user order`() =
        runBlocking {
            env.folders.put(
                "/local",
                "harbour.mp3",
                Tags(title = "Harbour Lights", artist = "Ana Ferreira", durationMs = 188_000L),
            )
            env.http.routeMethod("alpha", "search") {
                FakeReply.text("""{"items":[${trackJson("a1")}]}""")
            }
            env.http.routeMethod("alpha", "open") {
                FakeReply.text(openAudioJson("https://alpha.example/a1.mp3"))
            }
            env.http.routeMethod("beta", "search") {
                FakeReply.text("""{"items":[${trackJson("b1")}]}""")
            }
            env.http.routeMethod("beta", "open") {
                FakeReply.text(openAudioJson("https://beta.example/b1.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("alpha"))
                install(bridgePluginJs("beta"))
                library.addFolder("/local", "Local")
                val local =
                    library.shelf(Shelf.SAVED, Universe.MUSIC).awaitFirst { it.size == 1 }.single()

                // Local file opens directly without touching any plugin.
                val localState = playAndAwaitSettled(local)
                assertEquals(Status.PLAYING, localState.status)
                assertTrue(sound.loads.last().media.location.startsWith("/local/"))
                assertTrue(env.http.requests.isEmpty())

                // For a non-local item, user's plugin order decides.
                plugins.order(listOf("beta", "alpha"))
                val remote = wantedTrack("remote-1")
                val remoteState = playAndAwaitSettled(remote)
                assertEquals(Status.PLAYING, remoteState.status)
                assertEquals("https://beta.example/b1.mp3", sound.loads.last().media.location)
                assertEquals(0, env.http.callsTo("https://alpha.example/search").size)

                // Disabled plugin is skipped.
                plugins.enable("beta", false)
                val second = wantedTrack("remote-2")
                val secondState = playAndAwaitSettled(second)
                assertEquals(Status.PLAYING, secondState.status)
                assertEquals("https://alpha.example/a1.mp3", sound.loads.last().media.location)
            }
        }

    @Test
    fun `rule 8 - search passes like, writes SURE source once, and two items may share one source`() =
        runBlocking {
            env.http.routeMethod("west", "search") {
                FakeReply.text(
                    """{"items":[${trackJson("w1", "Harbour Lights (Remastered)", durationMs = 189_000L)}]}""",
                )
            }
            env.http.routeMethod("west", "open") {
                FakeReply.text(openAudioJson("https://west.example/w1.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("west"))
                val first = wantedTrack("item-1", isrc = "ZZTST0000099")
                library.like(first, true)

                val s1 = playAndAwaitSettled(first)
                assertEquals(Status.PLAYING, s1.status)
                assertEquals("https://west.example/w1.mp3", sound.loads.last().media.location)

                // Search query carried `like` with the wanted description.
                val searchCalls = env.http.callsTo("https://west.example/search")
                assertEquals(1, searchCalls.size)
                val arg = searchCalls.single().bodyJson()["arg"]!!.jsonObject
                val like = assertNotNull(arg["like"] as? JsonObject)
                assertEquals("Harbour Lights", like["title"]!!.jsonPrimitive.content)

                assertEquals("188000", like.getValue("durationMs").jsonPrimitive.content)
                assertEquals(
                    "Ana Ferreira",
                    like
                        .getValue("creators")
                        .jsonArray
                        .single()
                        .jsonObject
                        .getValue("name")
                        .jsonPrimitive
                        .content,
                )
                assertEquals(
                    "ZZTST0000099",
                    like.getValue("codes").jsonObject.getValue("isrc").jsonPrimitive.content,
                )
                assertEquals(
                    "w1",
                    env.http
                        .callsTo("https://west.example/open")
                        .single()
                        .bodyJson()
                        .getValue("arg")
                        .jsonObject
                        .getValue("id")
                        .jsonPrimitive
                        .content,
                )

                // Playing the same item again uses the written source and does not search again.
                val s2 = playAndAwaitSettled(first)
                assertEquals(Status.PLAYING, s2.status)
                assertEquals(1, env.http.callsTo("https://west.example/search").size)

                // A second distinct item can match and share the exact same (west, w1) source.
                val twin = wantedTrack("item-2")
                library.like(twin, true)
                val s3 = playAndAwaitSettled(twin)
                assertEquals(Status.PLAYING, s3.status)
                assertEquals("https://west.example/w1.mp3", sound.loads.last().media.location)
                val both = setOf(first.id, twin.id)
                library.marks.awaitFirst {
                    it.liked == both && it.unavailable.intersect(both).isEmpty()
                }
                val searches = env.http.callsTo("https://west.example/search").size
                assertEquals(Status.PLAYING, playAndAwaitSettled(first).status)
                assertEquals(Status.PLAYING, playAndAwaitSettled(twin).status)
                assertEquals(searches, env.http.callsTo("https://west.example/search").size)
            }
        }

    @Test
    fun `rule 8 - doubtful match is never opened, creates a question, and moves to next plugin`() =
        runBlocking {
            // Plugin 1 returns a DOUBTFUL candidate (6 s duration difference).
            env.http.routeMethod("first", "search") {
                FakeReply.text("""{"items":[${trackJson("d1", durationMs = 194_000L)}]}""")
            }
            env.http.routeMethod("first", "open") {
                FakeReply.text(openAudioJson("https://first.example/d1.mp3"))
            }
            // Plugin 2 returns a SURE match.
            env.http.routeMethod("second", "search") {
                FakeReply.text("""{"items":[${trackJson("s1", durationMs = 188_500L)}]}""")
            }
            env.http.routeMethod("second", "open") {
                FakeReply.text(openAudioJson("https://second.example/s1.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("first"))
                val item = wantedTrack("doubt-only")
                library.save(listOf(item), true)

                // Alone: doubtful must NEVER be opened, and becomes a question.
                val failed = playAndAwaitSettled(item)
                assertEquals(Problem.NOT_FOUND, failed.problem)
                assertEquals(0, env.http.callsTo("https://first.example/open").size)
                assertTrue(sound.loads.isEmpty())
                val questions =
                    library.questions.awaitFirst { it.any { q -> q.item.id == item.id } }
                assertEquals(1, questions.single { it.item.id == item.id }.choices.size)

                // Skip the remembered doubt in a queue, leaving the question open.
                val next = "Beryl Steps"
                env.folders.put("/next", "steps.mp3", Tags(title = next))
                library.addFolder("/next", "Next")
                val local =
                    library
                        .shelf(Shelf.SAVED, Universe.MUSIC)
                        .awaitFirst { rows ->
                            rows.any { it.title == next }
                        }
                        .single { it.title == next }
                player.play(listOf(item, local))
                player.state.awaitFirst {
                    it.current?.item?.id == local.id && it.status == Status.PLAYING
                }
                assertEquals("/next/steps.mp3", sound.loads.single().media.location)
                assertEquals(1, env.http.callsTo("https://first.example/search").size)
                assertTrue(library.questions.value.any { it.item.id == item.id })

                // With a second plugin that has a SURE match: doubtful first is skipped, second
                // opens.
                install(bridgePluginJs("second"))
                plugins.order(listOf("first", "second"))
                val another = wantedTrack("doubt-then-sure")
                val ok = playAndAwaitSettled(another)
                assertEquals(Status.PLAYING, ok.status)
                assertEquals(0, env.http.callsTo("https://first.example/open").size)
                assertEquals("https://second.example/s1.mp3", sound.loads.last().media.location)
                assertEquals(2, env.http.callsTo("https://first.example/search").size)
            }
        }

    @Test
    fun `rule 8 - failed search writes nothing so a later play retries the plugin`() = runBlocking {
        env.http.routeMethod("flaky", "search") {
            FakeReply.text("", status = 503)
        }
        env.http.routeMethod("flaky", "open") {
            FakeReply.text(openAudioJson("https://flaky.example/f1.mp3"))
        }

        env.run { sound ->
            install(bridgePluginJs("flaky"))
            val item = wantedTrack("retry-me")
            val firstTry = playAndAwaitSettled(item)
            assertEquals(Problem.UNAVAILABLE, firstTry.problem)

            env.http.routeMethod("flaky", "search") {
                FakeReply.text("""{"items":[${trackJson("f1")}]}""")
            }
            val secondTry = playAndAwaitSettled(item)
            assertEquals(Status.PLAYING, secondTry.status)
            assertEquals("https://flaky.example/f1.mp3", sound.loads.last().media.location)
            assertEquals(2, env.http.callsTo("https://flaky.example/search").size)
        }
    }

    @Test
    fun `rule 9 - a miss blocks new searches for exactly 30 days`() = runBlocking {
        env.http.routeMethod("empty", "search") {
            FakeReply.text("""{"items":[]}""")
        }
        env.http.routeMethod("empty", "open") {
            FakeReply.text(openAudioJson("https://empty.example/e1.mp3"))
        }
        env.run { sound ->
            install(bridgePluginJs("empty"))
            val missing = wantedTrack("missing-30d")
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
            assertEquals(1, env.http.callsTo("https://empty.example/search").size)

            // An unrelated install or update must not reset this plugin's miss.
            install(bridgePluginJs("unrelated", methods = listOf("lyrics")))
            install(bridgePluginJs("unrelated", version = 2, methods = listOf("lyrics")))
            env.clock += 30 * DAY_MS - 1
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
            assertEquals(1, env.http.callsTo("https://empty.example/search").size)

            // The blocked tap must not extend the deadline.
            env.clock += 1
            env.http.routeMethod("empty", "search") {
                FakeReply.text("""{"items":[${trackJson("e1")}]}""")
            }
            assertEquals(Status.PLAYING, playAndAwaitSettled(missing).status)
            assertEquals("https://empty.example/e1.mp3", sound.loads.last().media.location)
            assertEquals(2, env.http.callsTo("https://empty.example/search").size)
        }
    }

    @Test
    fun `rule 9 - doubtful and refused results still prevent searches after 100 days`() =
        runBlocking {
            env.http.routeMethod("maybe", "search") {
                FakeReply.text("""{"items":[${trackJson("m1", durationMs = 194_000L)}]}""")
            }
            env.http.routeMethod("maybe", "open") {
                FakeReply.text(openAudioJson("https://maybe.example/m1.mp3"))
            }

            env.run {
                install(bridgePluginJs("maybe"))
                val doubtfulItem = wantedTrack("doubt-forever")
                val refusedItem = wantedTrack("refused-forever")
                library.save(listOf(doubtfulItem, refusedItem), true)

                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtfulItem).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refusedItem).problem)
                library.questions.awaitFirst { qs ->
                    qs.any { it.item.id == refusedItem.id }
                }
                library.answer(refusedItem.id, null)
                val before = env.http.callsTo("https://maybe.example/search").size
                assertEquals(2, before)

                env.clock += 100 * DAY_MS
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtfulItem).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refusedItem).problem)
                assertEquals(before, env.http.callsTo("https://maybe.example/search").size)
                assertTrue(env.http.callsTo("https://maybe.example/open").isEmpty())
                assertEquals(
                    listOf(doubtfulItem.id),
                    library.questions
                        .awaitFirst { qs ->
                            qs.none { it.item.id == refusedItem.id }
                        }
                        .map { it.item.id },
                )
            }
        }

    @Test
    fun `rule 9 - update forgets not-found but never refused, remove forgets doubtful too`() =
        runBlocking {
            env.http.routeMethod("evo", "search") { body ->
                val title = body.likeTitle()
                if (title == "Missing Song") FakeReply.text("""{"items":[]}""")
                else
                    FakeReply.text(
                        """{"items":[${trackJson("d-$title", title, durationMs = 194_000L)}]}""",
                    )
            }
            fun searches(item: Item) =
                env.http.callsTo("https://evo.example/search").count {
                    it.bodyJson().likeTitle() == item.title
                }
            env.http.routeMethod("evo", "open") { body ->
                val id = body.getValue("arg").jsonObject.getValue("id").jsonPrimitive.content
                FakeReply.text(openAudioJson("https://evo.example/$id.mp3"))
            }

            val missing = wantedTrack("u-miss", title = "Missing Song")
            val refused = wantedTrack("u-ref", title = "Refused Song")
            val doubtful = wantedTrack("u-dbt", title = "Doubtful Song")
            env.run {
                install(bridgePluginJs("evo", version = 1))
                library.save(listOf(missing, refused, doubtful), true)

                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refused).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtful).problem)
                library.questions.awaitFirst { qs ->
                    qs.any { it.item.id == refused.id } && qs.any { it.item.id == doubtful.id }
                }
                library.answer(refused.id, null)

                library.questions.awaitFirst { it.map { q -> q.item.id } == listOf(doubtful.id) }
            }
            env.run { sound ->
                // The three decisions survive a restart, even if better results exist.
                env.http.routeMethod("evo", "search") { body ->
                    val title = body.likeTitle()
                    FakeReply.text(
                        """{"items":[${trackJson(title.substringBefore(" "), title)}]}""",
                    )
                }
                for (item in listOf(missing, refused, doubtful)) {
                    assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
                    assertEquals(1, searches(item))
                }
                // Updating forgets not-found, keeps doubtful and refused.
                install(bridgePluginJs("evo", version = 2))
                library.marks.awaitFirst { missing.id in it.saved && missing.id !in it.unavailable }
                assertEquals(2, searches(missing))
                assertEquals(Status.PLAYING, playAndAwaitSettled(missing).status)
                assertEquals("https://evo.example/Missing.mp3", sound.loads.last().media.location)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refused).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtful).problem)

                assertEquals(1, searches(refused))
                assertEquals(1, searches(doubtful))
                assertEquals(
                    "d-Doubtful Song",
                    library.questions
                        .awaitFirst { it.isNotEmpty() }
                        .single()
                        .choices
                        .single()
                        .source
                        ?.id,
                )

                val anotherMiss = wantedTrack("reinstall", "Mist Song")
                env.http.routeMethod("evo", "search") { FakeReply.text("""{"items":[]}""") }
                library.like(anotherMiss, true)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(anotherMiss).problem)
                // Removing forgets doubtful too, still never forgets refused.
                plugins.remove("evo")
                library.questions.awaitFirst { it.isEmpty() }
                env.http.routeMethod("evo", "search") { body ->
                    val title = body.likeTitle()
                    FakeReply.text(
                        """{"items":[${trackJson(title.substringBefore(" "), title)}]}""",
                    )
                }
                install(bridgePluginJs("evo", version = 2))
                library.marks.awaitFirst {
                    doubtful.id !in it.unavailable && anotherMiss.id !in it.unavailable
                }
                assertEquals(2, searches(anotherMiss))
                assertEquals(Status.PLAYING, playAndAwaitSettled(doubtful).status)
                assertEquals("https://evo.example/Doubtful.mp3", sound.loads.last().media.location)
                assertEquals(2, searches(doubtful))
                assertEquals(1, searches(refused))
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refused).problem)
            }
        }

    @Test
    fun `rule 10 - last failing plugin sets problem, else NOT_FOUND and player advances to next`() =
        runBlocking {
            env.http.routeMethod("p1", "search") { FakeReply.text("", status = 503) }
            env.http.routeMethod("p2", "search") { throw HttpFailed(HttpFailed.Reason.OFFLINE) }
            env.http.routeMethod("p3", "search") { FakeReply.text("""{"items":[]}""") }
            env.http.routeMethod("p4", "search") { body ->
                val text = body.likeTitle()
                if ("Good" in text)
                    FakeReply.text("""{"items":[${trackJson("g1", "Good Track")}]}""")
                else FakeReply.text("""{"items":[]}""")
            }
            env.http.routeMethod("p4", "open") {
                FakeReply.text(openAudioJson("https://p4.example/g1.mp3"))
            }

            env.run { sound ->
                // Last plugin that failed wins (p1 UNAVAILABLE, p2 OFFLINE, p3 NONE -> OFFLINE).
                install(bridgePluginJs("p1"))
                install(bridgePluginJs("p2"))
                install(bridgePluginJs("p3"))
                plugins.order(listOf("p1", "p2", "p3"))
                val item1 = wantedTrack("fail-last")
                assertEquals(Problem.OFFLINE, playAndAwaitSettled(item1).problem)
                // A failed open after a sure match is a failure too, even with an empty plugin
                // last.
                env.http.routeMethod("p1", "search") {
                    FakeReply.text("""{"items":[${trackJson("gone")}]}""")
                }
                env.http.routeMethod("p1", "open") { FakeReply.text("", status = 503) }
                plugins.order(listOf("p2", "p1", "p3"))
                assertEquals(
                    Problem.UNAVAILABLE,
                    playAndAwaitSettled(wantedTrack("open-fails")).problem,
                )
                assertEquals(1, env.http.callsTo("https://p1.example/open").size)

                // No plugin failed -> NOT_FOUND, and in a multi-item queue the player moves on.
                plugins.remove("p1")
                plugins.remove("p2")
                install(bridgePluginJs("p4"))
                val missing = wantedTrack("skip-me", title = "Nowhere")
                val playable = wantedTrack("play-me", title = "Good Track")
                player.play(listOf(missing, playable))
                val state =
                    player.state.awaitFirst {
                        it.status == Status.PLAYING && it.current?.item?.id == playable.id
                    }
                assertEquals(playable.id, state.current?.item?.id)
                assertEquals("https://p4.example/g1.mp3", sound.loads.last().media.location)
                plugins.remove("p3")
                plugins.remove("p4")
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(playable).problem)
            }
        }
}
