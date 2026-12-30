package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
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
        creator: String = "Ana Ferreira",
        durationMs: Long = 188_000L,
        isrc: String? = null,
    ) =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = title,
            creators = listOf(Creator(creator)),
            durationMs = durationMs,
            codes = Codes(isrc = isrc),
        )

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
                library.save(listOf(first), true)

                val s1 = playAndAwaitSettled(first)
                assertEquals(Status.PLAYING, s1.status)
                assertEquals("https://west.example/w1.mp3", sound.loads.last().media.location)

                // Search query carried `like` with the wanted description.
                val searchCalls = env.http.callsTo("https://west.example/search")
                assertEquals(1, searchCalls.size)
                val arg = searchCalls.single().bodyJson()["arg"]!!.jsonObject
                val like = assertNotNull(arg["like"] as? JsonObject)
                assertEquals("Harbour Lights", like["title"]!!.jsonPrimitive.content)

                // Playing the same item again uses the written source and does not search again.
                val s2 = playAndAwaitSettled(first)
                assertEquals(Status.PLAYING, s2.status)
                assertEquals(1, env.http.callsTo("https://west.example/search").size)

                // A second distinct item can match and share the exact same (west, w1) source.
                val twin = wantedTrack("item-2")
                library.save(listOf(twin), true)
                val s3 = playAndAwaitSettled(twin)
                assertEquals(Status.PLAYING, s3.status)
                assertEquals("https://west.example/w1.mp3", sound.loads.last().media.location)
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

                // With a second plugin that has a SURE match: doubtful first is skipped, second
                // opens.
                install(bridgePluginJs("second"))
                plugins.order(listOf("first", "second"))
                val another = wantedTrack("doubt-then-sure")
                val ok = playAndAwaitSettled(another)
                assertEquals(Status.PLAYING, ok.status)
                assertEquals(0, env.http.callsTo("https://first.example/open").size)
                assertEquals("https://second.example/s1.mp3", sound.loads.last().media.location)
            }
        }

    @Test
    fun `rule 8 - failed search writes nothing so a later play retries the plugin`() = runBlocking {
        var failSearch = true
        env.http.routeMethod("flaky", "search") {
            if (failSearch) FakeReply.text("", status = 503)
            else FakeReply.text("""{"items":[${trackJson("f1")}]}""")
        }
        env.http.routeMethod("flaky", "open") {
            FakeReply.text(openAudioJson("https://flaky.example/f1.mp3"))
        }

        env.run { sound ->
            install(bridgePluginJs("flaky"))
            val item = wantedTrack("retry-me")
            val firstTry = playAndAwaitSettled(item)
            assertEquals(Problem.UNAVAILABLE, firstTry.problem)

            failSearch = false
            val secondTry = playAndAwaitSettled(item)
            assertEquals(Status.PLAYING, secondTry.status)
            assertEquals("https://flaky.example/f1.mp3", sound.loads.last().media.location)
            assertEquals(2, env.http.callsTo("https://flaky.example/search").size)
        }
    }

    @Test
    fun `rule 9 - unmatched blocks none for 30 days and doubtful or refused forever`() =
        runBlocking {
            var returnSure = false
            env.http.routeMethod("empty", "search") {
                if (returnSure) FakeReply.text("""{"items":[${trackJson("e1")}]}""")
                else FakeReply.text("""{"items":[]}""")
            }
            env.http.routeMethod("empty", "open") {
                FakeReply.text(openAudioJson("https://empty.example/e1.mp3"))
            }
            env.http.routeMethod("maybe", "search") {
                FakeReply.text("""{"items":[${trackJson("m1", durationMs = 194_000L)}]}""")
            }
            env.http.routeMethod("maybe", "open") {
                FakeReply.text(openAudioJson("https://maybe.example/m1.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("empty"))
                val missing = wantedTrack("missing-30d")
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
                assertEquals(1, env.http.callsTo("https://empty.example/search").size)

                // 29 days later: still remembered, no new search.
                env.clock += 29 * DAY_MS
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
                assertEquals(1, env.http.callsTo("https://empty.example/search").size)

                // Past 30 days: searched again and now opens.
                env.clock += 2 * DAY_MS
                returnSure = true
                assertEquals(Status.PLAYING, playAndAwaitSettled(missing).status)
                assertEquals("https://empty.example/e1.mp3", sound.loads.last().media.location)
                assertEquals(2, env.http.callsTo("https://empty.example/search").size)

                // Doubtful and refused stop searches forever, even 100 days later.
                plugins.remove("empty")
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

                env.clock += 100 * DAY_MS
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtfulItem).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refusedItem).problem)
                assertEquals(before, env.http.callsTo("https://maybe.example/search").size)
            }
        }

    @Test
    fun `rule 9 - update forgets not-found but never refused, remove forgets doubtful too`() =
        runBlocking {
            var mode = "v1"
            env.http.routeMethod("evo", "search") { body ->
                val text = body["arg"]!!.jsonObject["text"]!!.jsonPrimitive.content
                when {
                    mode == "v1" && "Missing" in text -> FakeReply.text("""{"items":[]}""")
                    mode == "v1" ->
                        FakeReply.text(
                            """{"items":[${trackJson("d1", text, durationMs = 194_000L)}]}""",
                        )
                    else ->
                        FakeReply.text(
                            """{"items":[${trackJson("ok1", text, durationMs = 188_000L)}]}""",
                        )
                }
            }
            env.http.routeMethod("evo", "open") {
                FakeReply.text(openAudioJson("https://evo.example/ok1.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("evo", version = 1))
                val missing = wantedTrack("u-miss", title = "Missing Song")
                val refused = wantedTrack("u-ref", title = "Refused Song")
                val doubtful = wantedTrack("u-dbt", title = "Doubtful Song")
                library.save(listOf(missing, refused, doubtful), true)

                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(missing).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refused).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtful).problem)
                library.questions.awaitFirst { qs ->
                    qs.any { it.item.id == refused.id } && qs.any { it.item.id == doubtful.id }
                }
                library.answer(refused.id, null)

                // Updating forgets not-found, keeps doubtful and refused.
                mode = "v2"
                install(bridgePluginJs("evo", version = 2))
                assertEquals(Status.PLAYING, playAndAwaitSettled(missing).status)
                assertEquals("https://evo.example/ok1.mp3", sound.loads.last().media.location)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(refused).problem)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(doubtful).problem)

                // Removing forgets doubtful too, still never forgets refused.
                plugins.remove("evo")
                install(bridgePluginJs("evo", version = 2))
                assertEquals(Status.PLAYING, playAndAwaitSettled(doubtful).status)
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
                val text = body["arg"]!!.jsonObject["text"]!!.jsonPrimitive.content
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
            }
        }
}
