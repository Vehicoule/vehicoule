package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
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
                val arg = body.getValue("arg").jsonObject
                val text =
                    if ("like" in arg) body.likeTitle()
                    else arg.getValue("text").jsonPrimitive.content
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
                    """{"item":{"id":"alb1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5},"content":{"items":[${trackJson("m77", "Lumiere", durationMs = 202_000L)}]},"rows":[{"title":"Nearby","items":[${trackJson("m78","Harbour Lights")}]}]}""",
                )
            }
            env.http.routeMethod("mirror", "radio") { body ->
                val query = body.getValue("arg").jsonObject
                when (query["next"]?.jsonPrimitive?.content) {
                    null ->
                        FakeReply.text(
                            """{"items":[${trackJson("m91","Indigo Bell")}],"next":"radio/2"}""",
                        )
                    "radio/2" ->
                        FakeReply.text(
                            """{"items":[${trackJson("m77", "Lumiere", durationMs = 202_000L)}]}""",
                        )
                    else -> FakeReply.text("", status = 503)
                }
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
                library.marks.awaitFirst {
                    northOther.id in it.unavailable && libraryId in it.unavailable
                }
                install(
                    bridgePluginJs(
                        "mirror",
                        methods = listOf("search", "browse", "details", "radio", "open"),
                    ),
                )
                library.marks.awaitFirst {
                    northOther.id !in it.unavailable && libraryId !in it.unavailable
                }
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
                assertEquals(northOther.id, details.rows.single().items.single().id)

                // 4. Radio item returns libraryId when seeded with northOther.
                player.playRadio(northOther)
                val q = player.queue.awaitFirst { it.entries.size >= 3 }
                assertEquals(northOther.id, q.entries.first().item.id)
                assertEquals("Indigo Bell", q.entries[1].item.title)
                assertEquals(libraryId, q.entries[2].item.id)
                val radio = env.http.callsTo("https://mirror.example/radio")
                assertEquals(
                    listOf("m78", "m78"),
                    radio.map {
                        it.bodyJson()
                            .getValue("arg")
                            .jsonObject
                            .getValue("id")
                            .jsonPrimitive
                            .content
                    },
                )
            }
        }

    @Test
    fun `rule 14 - search follows user order and provider order, merges only SURE across plugins, keeps single-plugin duplicates`() =
        runBlocking {
            env.http.routeMethod("first", "search") {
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

                val found = searchDone("Harbour")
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
                assertEquals(
                    listOf("s1", "s2", "s3", "f2"),
                    reversed.list.items.map { it.source?.id },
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
    fun `rules 14 and 15 - filter every search emission and continuation even if the plugin ignores filters`() =
        runBlocking {
            env.http.routeMethod("mixed", "search") { body ->
                val cursor = body.getValue("arg").jsonObject["next"]?.jsonPrimitive?.content
                val n = if (cursor == null) 1 else cursor.toInt()
                val more = if (n < 3) ""","next":"${n + 1}"""" else ""
                // A person can occur in either universe. Kind filtering alone cannot reject both.
                FakeReply.text(
                    """{"items":[
                    {"id":"v$n","universe":"video","kind":"person","title":"Vale $n"},
                    {"id":"a$n","universe":"music","kind":"album","title":"Amber $n"},
                    {"id":"p$n","universe":"music","kind":"person","title":"Pine $n"},
                    {"id":"b$n","universe":"books","kind":"book","title":"Bay $n"},
                    ${trackJson("t$n","Trellis $n")}
                ]$more}""",
                )
            }
            env.run {
                install(
                    bridgePluginJs(
                        "mixed",
                        universes = listOf("music", "video", "books"),
                        methods = listOf("search"),
                    ),
                )
                for ((universe, kinds) in
                    listOf(
                        Universe.MUSIC to emptySet(),
                        Universe.MUSIC to setOf(Kind.PERSON, Kind.TRACK),
                        Universe.VIDEO to setOf(Kind.PERSON),
                        Universe.BOOKS to emptySet(),
                    )) {
                    fun checkFilters(list: ItemList) {
                        assertTrue(
                            list.items.all {
                                it.universe == universe && (kinds.isEmpty() || it.kind in kinds)
                            },
                        )
                    }
                    var list =
                        online
                            .search("Opal", universe, kinds)
                            .onEach { checkFilters(it.list) }
                            .awaitFirst { !it.loading }
                            .list
                    for (n in 1..3) {
                        if (n > 1)
                            list =
                                assertIs<Answer.Ok<ItemList>>(online.more(assertNotNull(list.next)))
                                    .value
                        checkFilters(list)
                        val expected =
                            when {
                                universe == Universe.VIDEO -> listOf("v$n")
                                universe == Universe.BOOKS -> listOf("b$n")
                                kinds.isEmpty() -> listOf("a$n", "p$n", "t$n")
                                else -> listOf("p$n", "t$n")
                            }
                        assertEquals(expected, list.items.map { it.source?.id })
                    }
                    assertNull(list.next)
                }
            }
        }

    @Test
    fun `rule 15 - next paginates search, details content and pages without re-asking finished plugins`() =
        runBlocking {
            env.http.routeMethod("onepage", "search") {
                FakeReply.text("""{"items":[${trackJson("op1", "One Page Track")}]}""")
            }
            env.http.routeMethod("paged", "search") { body ->
                when (body.getValue("arg").jsonObject["next"]?.jsonPrimitive?.content) {
                    null ->
                        FakeReply.text(
                            """{"items":[${trackJson("e1","Mica Pier")}],"next":"a:b/+雪="}""",
                        )
                    "a:b/+雪=" -> FakeReply.text("""{"items":[${trackJson("e2","Iron Pier")}]}""")
                    else -> FakeReply.text("", status = 503)
                }
            }
            env.http.routeMethod("paged", "browse") { body ->
                val cursor = body["arg"]!!.jsonObject["next"]?.jsonPrimitive?.content
                if (cursor == null) {
                    FakeReply.text(
                        """{"rows":[{"title":"Row 1","items":[${trackJson("p1", "Page One")}]}],"next":"b2"}""",
                    )
                } else if (cursor == "b2") {
                    FakeReply.text(
                        """{"rows":[{"title":"Row 2","items":[${trackJson("p2", "Page Two")}]}]}""",
                    )
                } else FakeReply.text("", status = 503)
            }

            env.run {
                install(
                    loadProvider("north"),
                ) // pageSize = 2, 5 music items for "Ana Ferreira" -> 3 pages
                install(bridgePluginJs("onepage", methods = listOf("search")))
                install(bridgePluginJs("paged", methods = listOf("browse", "search")))
                plugins.order(listOf("north", "onepage", "paged"))

                // Search pagination: north has 3 pages, onepage has 1 page.
                val page1 = searchDone("Ana Ferreira")
                assertEquals(1, env.http.callsTo("https://onepage.example/search").size)
                val next1 = assertNotNull(page1.list.next)
                val page2 = assertIs<Answer.Ok<ItemList>>(online.more(next1)).value
                assertEquals(
                    listOf("t1", "t2", "op1", "e1"),
                    page1.list.items.map { it.source?.id },
                )
                assertEquals(listOf("t3", "t5", "e2"), page2.items.map { it.source?.id })
                // `onepage` had no next cursor so it must NOT be asked again.
                assertEquals(1, env.http.callsTo("https://onepage.example/search").size)
                val next2 = assertNotNull(page2.next)
                val page3 = assertIs<Answer.Ok<ItemList>>(online.more(next2)).value
                assertEquals(listOf("a1"), page3.items.map { it.source?.id })
                assertEquals(2, env.http.callsTo("https://paged.example/search").size)
                assertEquals(1, env.http.callsTo("https://onepage.example/search").size)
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
                assertEquals(
                    listOf("t1", "t2", "t3", "t4", "t5"),
                    (det.content.items + dPage2.items + dPage3.items).map { it.source?.id },
                )
                assertNull(dPage3.next)

                // Page pagination via morePage.
                val home1 = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                val pNext = assertNotNull(home1.next)
                val home2 = assertIs<Answer.Ok<Page>>(online.morePage(pNext)).value
                assertEquals(listOf("Row 2"), home2.rows.map { it.title })
                assertNull(home2.next)
                // Corrupt real cursors too, without assuming any particular encoding or error
                // value.
                for (next in listOf(next1, dNext1, pNext)) {
                    val raw = next.value
                    for (broken in
                        listOf(
                            raw.dropLast(1),
                            raw.take(raw.length / 2),
                            raw + "\u0000",
                            "!" + raw.drop(1),
                        )) {
                        checkNoThrow(Next(broken))
                    }
                }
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
            for (bad in damaged) checkNoThrow(bad)
        }
    }

    private suspend fun LocalEngine.checkNoThrow(token: Next) {
        // Both failure and a partial or empty success are allowed.
        assertNotNull(online.more(token))
        assertNotNull(online.morePage(token))
    }
}
