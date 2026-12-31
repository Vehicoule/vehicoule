package org.vehicoule.engine.online

import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Tags
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.loadProvider
import org.vehicoule.engine.plugins.makePluginJs

/** Rules 16, 17 and 18: pages and cache, item details, and radio selection. */
class PageDetailsRadioTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    private fun trackJson(
        id: String,
        title: String,
        creator: String = "Ana Ferreira",
        ms: Long = 188_000L,
    ) =
        """{"id":"$id","universe":"music","kind":"track","title":"$title","creators":[{"name":"$creator"}],"durationMs":$ms}"""

    @Test
    fun `rule 16 - page combines browse-capable plugins in user order, Inside asks only its own, failing hides nothing`() =
        runBlocking {
            env.http.routeMethod("b1", "browse") { body ->
                val at = body["arg"]!!.jsonObject["at"]
                val title = if (at.toString().contains("cat1")) "Inside One" else "From B1"
                FakeReply.text(
                    """{"rows":[{"title":"$title","items":[${trackJson("t1", "Song One")}]}],"categories":[{"id":"cat1","title":"Calm"}]}""",
                )
            }
            env.http.routeMethod("b2", "browse") {
                FakeReply.text(
                    """{"rows":[{"title":"From B2","items":[${trackJson("t2", "Song Two")}]}],"categories":[{"id":"cat2","title":"Warm"}]}""",
                )
            }
            env.http.routeMethod("broken", "browse") { FakeReply.text("", status = 503) }

            env.run {
                install(bridgePluginJs("b1", methods = listOf("browse")))
                install(bridgePluginJs("b2", methods = listOf("browse")))
                install(bridgePluginJs("broken", methods = listOf("browse")))
                install(loadProvider("south")) // south cannot browse -> ignored
                plugins.order(listOf("b2", "broken", "b1", "south"))

                val home = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("From B2", "From B1"), home.rows.map { it.title })
                assertEquals(listOf("Warm", "Calm"), home.categories.map { it.place.title })
                assertEquals(listOf(PluginProblem("broken", Problem.UNAVAILABLE)), home.problems)

                // Disabling one plugin must not erase the other plugin's cached rows.
                plugins.enable("b2", false)
                val partial = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("From B1"), partial.rows.map { it.title })
                assertEquals(1, env.http.callsTo("https://b1.example/browse").size)
                plugins.enable("b2", true)
                // Inside asks ONLY its own plugin (b1), never b2 or broken.
                env.http.clearRecorded()
                val inside = online.page(home.categories.last().place).awaitFirst { !it.loading }
                assertEquals(listOf("Inside One"), inside.rows.map { it.title })
                assertEquals(1, env.http.callsTo("https://b1.example/browse").size)
                assertEquals(0, env.http.callsTo("https://b2.example/browse").size)
                assertEquals(0, env.http.callsTo("https://broken.example/browse").size)
            }
        }

    @Test
    fun `rule 16 - page is cached 10 minutes per plugin and language, stale shows with loading then replaces, offline keeps stale`() =
        runBlocking {
            val version = AtomicReference("v1")
            val blockNext = AtomicReference<CompletableDeferred<Unit>?>()
            fun hits() = env.http.callsTo("https://home.example/browse").size
            env.http.routeMethod("home", "browse") { body ->
                val lang = body["locale"]!!.jsonObject["language"]!!.jsonPrimitive.content
                blockNext.get()?.await()
                if (env.network.connection.value == Connection.NONE) {
                    throw HttpFailed(HttpFailed.Reason.OFFLINE)
                }
                val current = version.get()
                FakeReply.text(
                    """{"rows":[{"title":"$current-$lang","items":[${trackJson("h1", "Track $current")}]}]}""",
                )
            }

            env.run {
                install(bridgePluginJs("home", version = 1, methods = listOf("browse")))

                val first = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), first.rows.map { it.title })
                assertEquals(1, hits())

                // Just before 10 minutes: served from cache without calling plugin.
                env.clock += 10 * MINUTE_MS - 1
                val cached = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), cached.rows.map { it.title })
                assertEquals(1, hits())

                // Different language gets its own cache entry.
                settings.set(Preferences(language = "fr"))
                val french = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-fr"), french.rows.map { it.title })
                assertEquals(2, hits())

                // Back to English within 10 min: still cached.
                settings.set(Preferences(language = "en"))
                val backEn = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), backEn.rows.map { it.title })
                assertEquals(2, hits())
            }

            // Survives engine restart within the 10-minute window (proves `page` table
            // persistence).
            env.run {
                val persisted = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), persisted.rows.map { it.title })
                assertEquals(2, hits())

                // Past 10 minutes: stale shown immediately with loading=true, then replaced.
                env.clock += 2
                version.set("v2")
                val gate = CompletableDeferred<Unit>()
                blockNext.set(gate)
                val fresh =
                    online
                        .page(Place.Home(Universe.MUSIC))
                        .onEach { page ->
                            if (!gate.isCompleted && page.rows.isNotEmpty()) {
                                assertEquals(listOf("v1-en"), page.rows.map { it.title })
                                assertTrue(page.loading)
                                gate.complete(Unit)
                            }
                        }
                        .awaitFirst { !it.loading }
                assertTrue(gate.isCompleted)
                blockNext.set(null)
                assertEquals(listOf("v2-en"), fresh.rows.map { it.title })
                assertFalse(fresh.loading)

                // Past 10 minutes while offline: old cached page stays with OFFLINE problem.
                env.clock += 11 * MINUTE_MS
                env.network.connection.value = Connection.NONE
                val offline = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v2-en"), offline.rows.map { it.title })
                assertEquals(listOf(PluginProblem("home", Problem.OFFLINE)), offline.problems)

                // Updating or removing forgets the cached page immediately.
                env.network.connection.value = Connection.FREE
                val renewed = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v2-en"), renewed.rows.map { it.title })
                assertTrue(renewed.problems.isEmpty())
                version.set("v3")
                install(bridgePluginJs("home", version = 2, methods = listOf("browse")))
                val afterUpdate = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v3-en"), afterUpdate.rows.map { it.title })

                version.set("v4")
                plugins.remove("home")
                install(bridgePluginJs("home", version = 2, methods = listOf("browse")))
                val afterRemove = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v4-en"), afterRemove.rows.map { it.title })
            }
        }

    @Test
    fun `rule 17 - details emits local at once then plugin, local-only album never hits network, failure keeps local, gone plugin searches others`() =
        runBlocking {
            env.folders.put(
                "/music",
                "01.mp3",
                Tags(
                    title = "Shore One",
                    artist = "Ana Ferreira",
                    album = "Local Tide",
                    number = 1,
                    durationMs = 180_000L,
                ),
            )
            env.folders.put(
                "/music",
                "02.mp3",
                Tags(
                    title = "Shore Two",
                    artist = "Ana Ferreira",
                    album = "Local Tide",
                    number = 2,
                    durationMs = 190_000L,
                ),
            )
            val gate = CompletableDeferred<Unit>()
            env.http.routeMethod("east", "search") {
                FakeReply.text(
                    """{"items":[{"id":"ea1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5}]}""",
                )
            }
            env.http.routeMethod("east", "details") {
                gate.await()
                FakeReply.text(
                    """{"item":{"id":"ea1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5},"description":"From East","content":{"items":[${trackJson("et1", "Lumiere")},${trackJson("et2", "Harbour Lights")}]}}""",
                )
            }

            env.run {
                install(loadProvider("north"))
                install(bridgePluginJs("east", methods = listOf("search", "details")))
                library.addFolder("/music", "Music")
                val localAlbum =
                    library
                        .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM))
                        .awaitFirst { it.any { item -> item.title == "Local Tide" } }
                        .single { it.title == "Local Tide" }

                // Album that only comes from files NEVER uses the network.
                env.http.clearRecorded()
                val localDet = library.details(localAlbum).awaitFirst { !it.loading }
                assertEquals(2, localDet.content.items.size)
                assertTrue(env.http.requests.isEmpty())

                // Save one known track so even the failure path has real local content.
                plugins.enable("east", false)
                val northAlbum = searchDone("Low Tide").list.items.single { it.kind == Kind.ALBUM }
                val knownTrack = searchDone("Lumiere").list.items.single { it.kind == Kind.TRACK }
                library.save(listOf(northAlbum, knownTrack), true)
                plugins.remove("north")
                plugins.enable("east", true)
                val finalDet =
                    library
                        .details(northAlbum)
                        .onEach { details ->
                            if (!gate.isCompleted) {
                                assertEquals(northAlbum.id, details.item.id)
                                assertEquals(
                                    listOf(knownTrack.id),
                                    details.content.items.map { it.id },
                                )
                                gate.complete(Unit)
                            }
                        }
                        .awaitFirst { !it.loading && it.description != null }
                assertEquals(northAlbum.id, finalDet.item.id)
                assertEquals(
                    "ea1",
                    env.http
                        .callsTo("https://east.example/details")
                        .single()
                        .bodyJson()
                        .getValue("arg")
                        .jsonObject
                        .getValue("id")
                        .jsonPrimitive
                        .content,
                )
                assertFalse(finalDet.loading)
                assertEquals("From East", finalDet.description)
                assertEquals(2, finalDet.content.items.size)

                // If the plugin fails, local answer stays with the problem.
                env.http.routeMethod("east", "details") { FakeReply.text("", status = 503) }
                val failedDet =
                    library.details(northAlbum).awaitFirst { !it.loading && it.problem != null }
                assertEquals(northAlbum.id, failedDet.item.id)
                assertEquals(Problem.UNAVAILABLE, failedDet.problem)
                assertTrue(failedDet.content.items.any { it.id == knownTrack.id })
            }
        }

    @Test
    fun `rule 17 - no known content or source still allows an album search`() = runBlocking {
        val album = sampleAlbum("Opal Quay", count = 4).copy(id = ItemId("unknown-album"))
        val found =
            """{"id":"a4","universe":"music","kind":"album","title":"Opal Quay","creators":[{"name":"Ana Ferreira"}],"count":4}"""
        env.http.routeMethod("shelf", "search") { FakeReply.text("""{"items":[$found]}""") }
        env.http.routeMethod("shelf", "details") {
            FakeReply.text(
                """{"item":$found,"content":{"items":[${trackJson("s4","Opal Chimes")}]}}""",
            )
        }
        env.run {
            install(bridgePluginJs("shelf", methods = listOf("search", "details")))
            val details =
                library.details(album).awaitFirst { !it.loading && it.content.items.isNotEmpty() }
            assertEquals("Opal Chimes", details.content.items.single().title)
            assertEquals(
                album.title,
                env.http.callsTo("https://shelf.example/search").single().bodyJson().likeTitle(),
            )
        }
    }

    @Test
    fun `rule 17 - details falls back to another enabled plugin when the origin plugin fails`() =
        runBlocking {
            val album =
                sampleAlbum("Low Tide", count = 5)
                    .copy(source = org.vehicoule.api.Source("north", "a1"))
            val southAlbum =
                """{"id":"sa1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5}"""
            env.http.routeMethod("north", "details") { FakeReply.text("", status = 503) }
            env.http.routeMethod("south", "search") {
                FakeReply.text("""{"items":[$southAlbum]}""")
            }
            env.http.routeMethod("south", "details") {
                FakeReply.text("""{"item":$southAlbum,"description":"From South"}""")
            }

            env.run {
                install(bridgePluginJs("north", methods = listOf("search", "details")))
                install(bridgePluginJs("south", methods = listOf("search", "details")))
                library.save(listOf(album), true)
                val details = library.details(album).awaitFirst { !it.loading }
                assertEquals("From South", details.description)
            }
        }

    @Test
    fun `rule 18 - radio picks first plugin in order that can, has or SURE-finds the item, and returns non-empty`() =
        runBlocking {
            routeNorthOpen(env.http)
            env.http.routeMethod("empty-radio", "search") {
                FakeReply.text("""{"items":[${trackJson("er1", "Lumiere", ms = 201_000L)}]}""")
            }
            env.http.routeMethod("empty-radio", "radio") { FakeReply.text("""{"items":[]}""") }
            env.http.routeMethod("doubt-radio", "search") {
                FakeReply.text("""{"items":[${trackJson("dr1", "Lumiere", ms = 207_000L)}]}""")
            }
            env.http.routeMethod("doubt-radio", "radio") {
                FakeReply.text("""{"items":[${trackJson("bad", "Should Never Run")}]}""")
            }

            env.run {
                install(loadProvider("north"))
                val seed = searchDone("Lumiere").list.items.single { it.title == "Lumière" }
                library.save(listOf(seed), true)

                // Remove north; install empty-radio (returns []), doubt-radio (only DOUBTFUL ->
                // must not call radio), and south (SURE match + radio).
                plugins.remove("north")
                install(bridgePluginJs("empty-radio", methods = listOf("search", "radio")))
                install(bridgePluginJs("doubt-radio", methods = listOf("search", "radio")))
                install(loadProvider("south"))
                env.http.routeMethod("last", "search") {
                    FakeReply.text("""{"items":[${trackJson("last1","Lumiere", ms = 201_000L)}]}""")
                }
                env.http.routeMethod("last", "radio") {
                    FakeReply.text("""{"items":[${trackJson("bad","Too Late")}]}""")
                }
                install(bridgePluginJs("last", methods = listOf("search", "radio")))
                plugins.order(listOf("empty-radio", "doubt-radio", "south", "last"))

                player.playRadio(seed)
                val queue = player.queue.awaitFirst { it.entries.size > 1 }
                assertEquals(seed.id, queue.entries.first().item.id)
                val addedTitles = queue.entries.drop(1).map { it.item.title }
                assertTrue("Only in the South" in addedTitles)
                assertTrue("Should Never Run" !in addedTitles)
                assertEquals(1, env.http.callsTo("https://empty-radio.example/radio").size)
                assertEquals(0, env.http.callsTo("https://doubt-radio.example/radio").size)
                assertTrue("Too Late" !in addedTitles)
            }
        }

    @Test
    fun `a plugin is told the language and region the user chose, else those of the system`() =
        runBlocking {
            env.run {
                val body =
                    """async search(query, host) { return { items: [{ id: "1", universe: "music",
                    kind: "track", title: host.locale.language + "-" + host.locale.region }] }; }"""
                install(makePluginJs("echo", body = body))
                suspend fun told() = searchDone("x").list.items.single().title
                assertEquals("en-US", told())
                settings.set(Preferences(language = "ja"))
                assertEquals("ja-US", told())
                settings.set(Preferences(language = "ja", region = "JP"))
                assertEquals("ja-JP", told())
            }
        }
}
