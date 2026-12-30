package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.loadProvider

/** Rules 13, 14 and 15: library ID projection, merged search, hostile resilience, and paging. */
class SearchAndPagingTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun trackJson(
        id: String,
        title: String,
        creator: String = "Ana Ferreira",
        durationMs: Long = 188_000L,
    ) =
        """{"id":"$id","universe":"music","kind":"track","title":"$title","creators":[{"name":"$creator"}],"durationMs":$durationMs}"""

    @Test
    fun `rule 13 - plugin results take the library item ID everywhere (search, page, details, radio)`() =
        runBlocking {
            routeNorthOpen(env.http)
            env.http.routeMethod("mirror", "search") { body ->
                val text = body["arg"]!!.jsonObject["text"]!!.jsonPrimitive.content
                val json =
                    if ("Harbour" in text) trackJson("m78", "Harbour Lights", durationMs = 188_000L)
                    else trackJson("m77", "Lumiere", durationMs = 202_000L)
                FakeReply.text("""{"items":[$json]}""")
            }
            env.http.routeMethod("mirror", "browse") {
                FakeReply.text(
                    """{"rows":[{"title":"Picks","items":[${trackJson("m77", "Lumiere", durationMs = 202_000L)}]}]}""",
                )
            }
            env.http.routeMethod("mirror", "details") {
                FakeReply.text(
                    """{"item":{"id":"alb1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5},"content":{"items":[${trackJson("m77", "Lumiere", durationMs = 202_000L)}]}}""",
                )
            }
            env.http.routeMethod("mirror", "radio") {
                FakeReply.text(
                    """{"items":[${trackJson("m77", "Lumiere", durationMs = 202_000L)}]}""",
                )
            }
            env.http.routeMethod("mirror", "open") {
                FakeReply.text(openAudioJson("https://mirror.example/m77.mp3"))
            }

            env.run {
                install(loadProvider("north"))
                val northLumiere = searchDone("Lumiere").list.items.single { it.title == "Lumière" }
                val northOther =
                    searchDone("Harbour Lights").list.items.single { it.title == "Harbour Lights" }
                library.save(listOf(northLumiere, northOther), true)
                val libraryId = northLumiere.id

                // Switch to mirror and let it match both north tracks to mirror IDs.
                plugins.remove("north")
                install(
                    bridgePluginJs(
                        "mirror",
                        methods = listOf("search", "browse", "details", "radio", "open"),
                    ),
                )
                assertEquals(Status.PLAYING, playAndAwaitSettled(northLumiere).status)
                assertEquals(Status.PLAYING, playAndAwaitSettled(northOther).status)

                // 1. Search returns libraryId.
                val found = searchDone("Lumiere").list.items.single()
                assertEquals(libraryId, found.id)

                // 2. Page row item returns libraryId.
                val page = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(libraryId, page.rows.single().items.single().id)

                // 3. Details content item returns libraryId.
                val album =
                    org.vehicoule.api.Item(
                        id = org.vehicoule.api.ItemId("mirror-alb"),
                        universe = Universe.MUSIC,
                        kind = org.vehicoule.api.Kind.ALBUM,
                        title = "Low Tide",
                        source = org.vehicoule.api.Source("mirror", "alb1"),
                    )
                val details =
                    library.details(album).awaitFirst {
                        !it.loading && it.content.items.isNotEmpty()
                    }
                assertEquals(libraryId, details.content.items.single().id)

                // 4. Radio item returns libraryId when seeded with northOther.
                player.playRadio(northOther)
                val q = player.queue.awaitFirst { it.entries.size >= 2 }
                assertEquals(libraryId, q.entries[1].item.id)
            }
        }

    @Test
    fun `rule 14 - search follows user order and provider order, merges only SURE across plugins, keeps single-plugin duplicates`() =
        runBlocking {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            env.http.routeMethod("first", "search") {
                firstStarted.complete(Unit)
                releaseFirst.await()
                FakeReply.text(
                    """{"items":[
                        ${trackJson("f1", "Harbour Lights", durationMs = 188_000L)},
                        ${trackJson("f1-dup", "Harbour Lights", durationMs = 188_000L)},
                        ${trackJson("f2", "Echoes of Dawn", durationMs = 200_000L)}
                    ]}""",
                )
            }
            env.http.routeMethod("second", "search") {
                FakeReply.text(
                    """{"items":[
                        ${trackJson("s1", "Harbour Lights (Remastered)", durationMs = 189_000L)},
                        ${trackJson("s2", "Echoes of Dawn", durationMs = 206_000L)},
                        ${trackJson("s3", "Harbour Lights - Karaoke Version", "Sing It Yourself", 188_000L)}
                    ]}""",
                )
            }

            env.run {
                install(bridgePluginJs("first", methods = listOf("search")))
                install(bridgePluginJs("second", methods = listOf("search")))
                plugins.order(listOf("first", "second"))

                // Even though `second` finishes while `first` is blocked, final order follows user
                // order.
                val job = async { searchDone("Harbour") }
                withTimeout(AWAIT_MS) { firstStarted.await() }
                releaseFirst.complete(Unit)
                val found = job.await()
                assertEquals(emptyList(), found.problems)

                // `first` keeps BOTH f1 and f1-dup (single-plugin duplicates untouched);
                // `second`'s s1 is SURE with f1 -> dropped (first stays);
                // `second`'s s2 is DOUBTFUL with f2 (6 s apart) -> kept separate;
                // `second`'s s3 is NONE -> kept separate.
                val ids = found.list.items.map { it.source?.plugin to it.source?.id }
                assertEquals(
                    listOf(
                        "first" to "f1",
                        "first" to "f1-dup",
                        "first" to "f2",
                        "second" to "s2",
                        "second" to "s3",
                    ),
                    ids,
                )

                // Reversing user plugin order puts `second` first; `second`'s s1 now wins over f1.
                plugins.order(listOf("second", "first"))
                val reversed = searchDone("Harbour")
                val reversedPlugins = reversed.list.items.mapNotNull { it.source?.plugin }
                assertEquals("second", reversedPlugins.first())
                assertTrue(
                    reversed.list.items.any {
                        it.source?.plugin == "second" && it.source?.id == "s1"
                    },
                )
                assertTrue(
                    reversed.list.items.none {
                        it.source?.plugin == "first" && it.source?.id == "f1"
                    },
                )
            }
        }

    @Test
    fun `rule 14 - failing and hostile plugins are named in problems and hide nothing`() =
        runBlocking {
            env.http.routeMethod("good", "search") {
                FakeReply.text("""{"items":[${trackJson("g1", "Safe Harbour")}]}""")
            }
            env.http.routeMethod("broken", "search") { FakeReply.text("", status = 503) }

            env.run {
                install(bridgePluginJs("good", methods = listOf("search")))
                install(bridgePluginJs("broken", methods = listOf("search")))
                install(loadProvider("hostile"))

                // `forge-offline` triggers a hostile forged-error path -> PLUGIN_FAILED, never
                // OFFLINE.
                val found = searchDone("forge-offline")
                assertEquals(listOf("Safe Harbour"), found.list.items.map { it.title })
                assertEquals(
                    setOf(
                        PluginProblem("broken", Problem.UNAVAILABLE),
                        PluginProblem("hostile", Problem.PLUGIN_FAILED),
                    ),
                    found.problems.toSet(),
                )

                // Oversized hostile return hides nothing either.
                val found2 = searchDone("huge-return")
                assertEquals(listOf("Safe Harbour"), found2.list.items.map { it.title })
                assertTrue(PluginProblem("hostile", Problem.PLUGIN_FAILED) in found2.problems)
            }
        }

    @Test
    fun `rule 15 - next paginates search, details content and pages without re-asking finished plugins`() =
        runBlocking {
            env.http.routeMethod("onepage", "search") {
                FakeReply.text("""{"items":[${trackJson("op1", "One Page Track")}]}""")
            }
            env.http.routeMethod("paged", "browse") { body ->
                val cursor = body["arg"]!!.jsonObject["next"]?.jsonPrimitive?.content
                if (cursor == null) {
                    FakeReply.text(
                        """{"rows":[{"title":"Row 1","items":[${trackJson("p1", "Page One")}]}],"next":"b2"}""",
                    )
                } else {
                    assertEquals("b2", cursor)
                    FakeReply.text(
                        """{"rows":[{"title":"Row 2","items":[${trackJson("p2", "Page Two")}]}]}""",
                    )
                }
            }

            env.run {
                install(
                    loadProvider("north"),
                ) // pageSize = 2, 5 music items for "Ana Ferreira" -> 3 pages
                install(bridgePluginJs("onepage", methods = listOf("search")))
                install(bridgePluginJs("paged", methods = listOf("browse")))

                // Search pagination: north has 3 pages, onepage has 1 page.
                val page1 = searchDone("Ana Ferreira")
                assertEquals(1, env.http.callsTo("https://onepage.example/search").size)
                val next1 = assertNotNull(page1.list.next)
                val page2 = assertIs<Answer.Ok<ItemList>>(online.more(next1)).value
                assertTrue(page2.items.isNotEmpty())
                // `onepage` had no next cursor so it must NOT be asked again.
                assertEquals(1, env.http.callsTo("https://onepage.example/search").size)
                val next2 = assertNotNull(page2.next)
                val page3 = assertIs<Answer.Ok<ItemList>>(online.more(next2)).value
                assertTrue(page3.items.isNotEmpty())
                assertNull(page3.next)

                // Details content pagination on north album a1 (5 tracks, pageSize = 2).
                val album =
                    searchDone("Low Tide").list.items.single {
                        it.kind == org.vehicoule.api.Kind.ALBUM
                    }
                val det =
                    library.details(album).awaitFirst {
                        !it.loading && it.content.items.isNotEmpty()
                    }
                assertEquals(2, det.content.items.size)
                val dNext1 = assertNotNull(det.content.next)
                val dPage2 = assertIs<Answer.Ok<ItemList>>(online.more(dNext1)).value
                assertEquals(2, dPage2.items.size)
                val dPage3 =
                    assertIs<Answer.Ok<ItemList>>(online.more(assertNotNull(dPage2.next))).value
                assertEquals(1, dPage3.items.size)
                assertNull(dPage3.next)

                // Page pagination via morePage.
                val home1 = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                val pNext = assertNotNull(home1.next)
                val home2 = assertIs<Answer.Ok<Page>>(online.morePage(pNext)).value
                assertEquals(listOf("Row 2"), home2.rows.map { it.title })
                assertNull(home2.next)
            }
        }

    @Test
    fun `rule 15 - more and morePage never throw on damaged tokens`() = runBlocking {
        env.run {
            val damaged =
                listOf(
                    Next(""),
                    Next("not-json-or-base64"),
                    Next("{broken"),
                    Next("""{"version":999,"plugins":[]}"""),
                    Next("x".repeat(10_000)),
                )
            for (bad in damaged) {
                val listAns = online.more(bad)
                if (listAns is Answer.Ok) {
                    assertTrue(listAns.value.items.isEmpty())
                    assertNull(listAns.value.next)
                }
                val pageAns = online.morePage(bad)
                if (pageAns is Answer.Ok) {
                    assertTrue(pageAns.value.rows.isEmpty())
                    assertNull(pageAns.value.next)
                }
            }
        }
    }
}
