package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.FakeReply

/** Rule 11: questions flow, answering with a choice or null, and protecting user answers. */
class QuestionsTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun wanted(id: String, title: String = "Harbour Lights") =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = title,
            creators = listOf(Creator("Ana Ferreira")),
            durationMs = 188_000L,
        )

    private fun doubtfulJson(
        id: String,
        title: String = "Harbour Lights",
        durationMs: Long = 194_000L,
    ) =
        """{"id":"$id","universe":"music","kind":"track","title":"$title","creators":[{"name":"Ana Ferreira"}],"durationMs":$durationMs}"""

    @Test
    fun `rule 11 - questions gathers choices from all enabled plugins for touched unopenable items only`() =
        runBlocking {
            env.http.routeMethod("p1", "search") {
                FakeReply.text("""{"items":[${doubtfulJson("c1", durationMs = 193_000L)}]}""")
            }
            env.http.routeMethod("p1", "open") {
                FakeReply.text(openAudioJson("https://p1.example/c1.mp3"))
            }
            env.http.routeMethod("p2", "search") {
                FakeReply.text("""{"items":[${doubtfulJson("c2", durationMs = 195_000L)}]}""")
            }
            env.http.routeMethod("p2", "open") {
                FakeReply.text(openAudioJson("https://p2.example/c2.mp3"))
            }

            env.run {
                install(bridgePluginJs("p1"))
                install(bridgePluginJs("p2"))

                val touched = wanted("touched-1")
                library.save(listOf(touched), true)
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(touched).problem)

                // Both plugins' doubtful choices appear together under one Question.
                val q =
                    library.questions
                        .awaitFirst { qs ->
                            qs.any { it.item.id == touched.id && it.choices.size == 2 }
                        }
                        .single { it.item.id == touched.id }
                assertEquals(setOf("p1", "p2"), q.choices.mapNotNull { it.source?.plugin }.toSet())

                // Disabling p1 drops its choices while p2 stays.
                plugins.enable("p1", false)
                val afterDisable =
                    library.questions
                        .awaitFirst { qs ->
                            qs.any { it.item.id == touched.id && it.choices.size == 1 }
                        }
                        .single { it.item.id == touched.id }
                assertEquals("p2", afterDisable.choices.single().source?.plugin)

                plugins.enable("p1", true)
                library.questions.awaitFirst { qs -> qs.singleOrNull()?.choices?.size == 2 }
                assertEquals(1, env.http.callsTo("https://p1.example/search").size)
                plugins.enable("p1", false)
                // Removing p2 leaves no choices -> question disappears.
                plugins.remove("p2")
                library.questions.awaitFirst { qs -> qs.none { it.item.id == touched.id } }
            }
        }

    @Test
    fun `rule 11 - item openable by another enabled plugin is hidden from questions until unopenable`() =
        runBlocking {
            env.http.routeMethod("origin", "search") {
                FakeReply.text(
                    """{"items":[{"id":"o1","universe":"music","kind":"track","title":"Harbour Lights","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]}""",
                )
            }
            env.http.routeMethod("origin", "open") {
                FakeReply.text(openAudioJson("https://origin.example/o1.mp3"))
            }
            env.http.routeMethod("alt", "search") {
                FakeReply.text("""{"items":[${doubtfulJson("a1", durationMs = 194_000L)}]}""")
            }
            env.http.routeMethod("alt", "open") {
                FakeReply.text(openAudioJson("https://alt.example/a1.mp3"))
            }

            env.run {
                install(bridgePluginJs("origin"))
                val item = searchDone("Harbour Lights").list.items.single()
                library.like(item, true)
                install(bridgePluginJs("alt"))

                // While origin is enabled, nothing asks a question.
                assertFalse(library.questions.value.any { it.item.id == item.id })

                // Disable origin -> item becomes unopenable -> alt's doubtful choice becomes a
                // question.
                plugins.enable("origin", false)
                library.questions.awaitFirst { qs -> qs.any { it.item.id == item.id } }
                assertTrue(env.http.callsTo("https://alt.example/open").isEmpty())

                // Re-enable origin -> openable again -> disappears from questions.
                plugins.enable("origin", true)
                library.questions.awaitFirst { qs -> qs.none { it.item.id == item.id } }
            }
        }

    @Test
    fun `rule 11 - answer with choice writes user source, makes item playable, and replaces match`() =
        runBlocking {
            val item = wanted("answer-me")
            val later = wanted("auto-then-user", "Cobalt Bell")
            env.http.routeMethod("p1", "search") { body ->
                val title = body.likeTitle()
                val list =
                    if (title == item.title) {
                        listOf(
                            doubtfulJson("pick-a"),
                            doubtfulJson("pick-b", durationMs = 195_000L),
                        )
                    } else listOf(doubtfulJson("pick-later", later.title))
                FakeReply.text("""{"items":[${list.joinToString()}]}""")
            }
            env.http.routeMethod("p1", "open") { body ->
                val id = body["arg"]!!.jsonObject["id"]!!.jsonPrimitive.content
                FakeReply.text(openAudioJson("https://p1.example/$id.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("p1"))
                library.save(listOf(item, later), true)
                library.marks.awaitFirst { item.id in it.unavailable && later.id in it.unavailable }

                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
                val q =
                    library.questions
                        .awaitFirst { qs -> qs.any { it.item.id == item.id } }
                        .single { it.item.id == item.id }
                val chosen = q.choices.first { it.source?.id == "pick-b" }

                library.answer(item.id, chosen)
                library.questions.awaitFirst { qs -> qs.none { it.item.id == item.id } }
                library.marks.awaitFirst { item.id !in it.unavailable }

                // The chosen source now plays.
                assertEquals(Status.PLAYING, playAndAwaitSettled(item).status)
                assertEquals("https://p1.example/pick-b.mp3", sound.loads.last().media.location)

                // Keep a choice from this very item's question while automatic matching catches up.
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(later).problem)
                val lateChoice =
                    library.questions
                        .awaitFirst { qs -> qs.any { it.item.id == later.id } }
                        .single { it.item.id == later.id }
                        .choices
                        .single()
                env.http.routeMethod("p1", "search") { body ->
                    val title =
                        if ("like" in body.getValue("arg").jsonObject) body.likeTitle()
                        else later.title
                    val id = if (title == item.title) "auto-1" else "auto-2"
                    FakeReply.text("""{"items":[${doubtfulJson(id, title, 188_000L)}]}""")
                }
                install(bridgePluginJs("p1", version = 2))
                assertEquals(Status.PLAYING, playAndAwaitSettled(item).status)
                assertEquals("https://p1.example/pick-b.mp3", sound.loads.last().media.location)
                plugins.remove("p1")
                library.marks.awaitFirst { item.id in it.unavailable }
                install(bridgePluginJs("p1", version = 2))
                library.marks.awaitFirst {
                    later.id !in it.unavailable && item.id !in it.unavailable
                }
                assertEquals(Status.PLAYING, playAndAwaitSettled(later).status)
                assertEquals("https://p1.example/auto-2.mp3", sound.loads.last().media.location)
                library.answer(later.id, lateChoice)
                assertEquals(Status.PLAYING, playAndAwaitSettled(later).status)
                assertEquals("https://p1.example/pick-later.mp3", sound.loads.last().media.location)
            }

            env.run { sound ->
                install(bridgePluginJs("p1", version = 3))
                for ((track, id) in listOf(item to "pick-b", later to "pick-later")) {
                    assertEquals(Status.PLAYING, playAndAwaitSettled(track).status)
                    assertEquals("https://p1.example/$id.mp3", sound.loads.last().media.location)
                }
                // The old automatic source is no longer attached to this library item.
                val old = searchDone("Cobalt Bell").list.items.single()
                assertEquals("auto-2", old.source?.id)
                assertTrue(old.id != later.id)
            }
        }

    @Test
    fun `rule 11 - answer null refuses all pending choices for good`() = runBlocking {
        env.http.routeMethod("p1", "search") {
            FakeReply.text("""{"items":[${doubtfulJson("c1")}]}""")
        }
        env.http.routeMethod("p2", "search") {
            FakeReply.text("""{"items":[${doubtfulJson("c2")}]}""")
        }

        env.run {
            install(bridgePluginJs("p1"))
            install(bridgePluginJs("p2"))
            val item = wanted("refuse-all")
            library.save(listOf(item), true)

            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
            library.questions.awaitFirst { qs ->
                qs.any { it.item.id == item.id && it.choices.size == 2 }
            }

            assertTrue(env.http.requests.none { it.url.endsWith("/open") })
            val searches = env.http.requests.size
            assertEquals(2, searches)
            library.answer(item.id, null)
            library.questions.awaitFirst { qs -> qs.none { it.item.id == item.id } }

            // Re-playing and updating plugins must not bring the refused choices back.
            install(bridgePluginJs("p1", version = 2))
            install(bridgePluginJs("p2", version = 2))
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
            assertEquals(searches, env.http.requests.size)
            assertTrue(library.questions.value.none { it.item.id == item.id })
        }
    }

    @Test
    fun `questions never offer choices from plugins that cannot open the item`() = runBlocking {
        env.http.routeMethod("radio-only", "search") { body ->
            FakeReply.text("""{"items":[${doubtfulJson("r1", body.likeTitle(), 194_000L)}]}""")
        }
        env.http.routeMethod("meta", "search") { body ->
            FakeReply.text("""{"items":[${doubtfulJson("m1", body.likeTitle(), 194_000L)}]}""")
        }
        env.http.routeMethod("dropped", "search") { body ->
            FakeReply.text("""{"items":[${doubtfulJson("d1", body.likeTitle(), 194_000L)}]}""")
        }

        env.run {
            install(bridgePluginJs("radio-only", methods = listOf("search", "radio")))
            install(bridgePluginJs("meta", methods = listOf("search", "details")))

            // 1. playRadio with a search+radio plugin records doubtful choices, not openable.
            val radioTrack = wanted("radio-track")
            library.save(listOf(radioTrack), true)
            player.playRadio(radioTrack)
            withTimeout(AWAIT_MS) {
                while (env.http.callsTo("https://radio-only.example/search").isEmpty()) {
                    delay(20)
                }
            }

            // 2. details on a track from a removed origin plugin searches meta (details-only).
            val sourced = wanted("sourced-track", "Salt Air").copy(source = Source("gone", "g1"))
            library.save(listOf(sourced), true)
            library.details(sourced).awaitFirst { !it.loading }
            assertTrue(env.http.callsTo("https://meta.example/search").isNotEmpty())

            // 3. A plugin that loses OPEN on update must stop showing its pending choices.
            install(bridgePluginJs("dropped", version = 1, methods = listOf("search", "open")))
            val updated = wanted("dropped-track", "Cold Pier")
            library.save(listOf(updated), true)
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(updated).problem)
            library.questions.awaitFirst { qs -> qs.any { it.item.id == updated.id } }
            assertTrue(
                library.questions.value.all { q ->
                    q.choices.none { it.source?.plugin in setOf("radio-only", "meta") }
                },
                "non-openable plugin choices leaked: ${library.questions.value}",
            )
            install(bridgePluginJs("dropped", version = 2, methods = listOf("search")))

            library.questions.awaitFirst { qs -> qs.none { it.item.id == updated.id } }
            assertTrue(
                library.questions.value.none {
                    it.item.id in setOf(radioTrack.id, sourced.id, updated.id)
                },
                "unexpected questions: ${library.questions.value}",
            )
        }
    }
}
