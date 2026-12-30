package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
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
                assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
                library.questions.awaitFirst { qs -> qs.any { it.item.id == item.id } }

                // Re-enable origin -> openable again -> disappears from questions.
                plugins.enable("origin", true)
                library.questions.awaitFirst { qs -> qs.none { it.item.id == item.id } }
            }
        }

    @Test
    fun `rule 11 - answer with choice writes user source, makes item playable, and replaces match`() =
        runBlocking {
            var returnFirst = true
            env.http.routeMethod("p1", "search") {
                val list =
                    if (returnFirst) {
                        """[${doubtfulJson("pick-a", durationMs = 194_000L)},${doubtfulJson("pick-b", durationMs = 195_000L)}]"""
                    } else {
                        """[{"id":"auto-1","universe":"music","kind":"track","title":"Harbour Lights","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]"""
                    }
                FakeReply.text("""{"items":$list}""")
            }
            env.http.routeMethod("p1", "open") { body ->
                val id = body["arg"]!!.jsonObject["id"]!!.jsonPrimitive.content
                FakeReply.text(openAudioJson("https://p1.example/$id.mp3"))
            }

            env.run { sound ->
                install(bridgePluginJs("p1"))
                val item = wanted("answer-me")
                library.save(listOf(item), true)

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

                // A user answer is never replaced by automatic matching even after plugin update.
                returnFirst = false
                install(bridgePluginJs("p1", version = 2))
                assertEquals(Status.PLAYING, playAndAwaitSettled(item).status)
                assertEquals("https://p1.example/pick-b.mp3", sound.loads.last().media.location)

                // Answering replaces an existing `match` source of that same plugin.
                val autoItem = wanted("auto-then-user")
                library.save(listOf(autoItem), true)
                assertEquals(Status.PLAYING, playAndAwaitSettled(autoItem).status)
                assertEquals("https://p1.example/auto-1.mp3", sound.loads.last().media.location)

                library.answer(autoItem.id, chosen)
                assertEquals(Status.PLAYING, playAndAwaitSettled(autoItem).status)
                assertEquals("https://p1.example/pick-b.mp3", sound.loads.last().media.location)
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

            library.answer(item.id, null)
            library.questions.awaitFirst { qs -> qs.none { it.item.id == item.id } }

            // Re-playing and updating plugins must not bring the refused choices back.
            install(bridgePluginJs("p1", version = 2))
            install(bridgePluginJs("p2", version = 2))
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(item).problem)
            assertTrue(library.questions.value.none { it.item.id == item.id })
        }
    }
}
