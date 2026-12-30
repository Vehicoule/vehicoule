package org.vehicoule.engine.online

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Details
import org.vehicoule.api.Kind
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Tags
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.loadProvider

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

                // Inside asks ONLY its own plugin (b1), never b2 or broken.
                env.http.clearRecorded()
                val inside =
                    online
                        .page(Place.Inside(Universe.MUSIC, "Calm", Source("b1", "cat1")))
                        .awaitFirst { !it.loading }
                assertEquals(listOf("Inside One"), inside.rows.map { it.title })
                assertEquals(1, env.http.callsTo("https://b1.example/browse").size)
                assertEquals(0, env.http.callsTo("https://b2.example/browse").size)
                assertEquals(0, env.http.callsTo("https://broken.example/browse").size)
            }
        }

    @Test
    fun `rule 16 - page is cached 10 minutes per plugin and language, stale shows with loading then replaces, offline keeps stale`() =
        runBlocking {
            var version = "v1"
            var blockNext: CompletableDeferred<Unit>? = null
            var hitCount = 0
            env.http.routeMethod("home", "browse") { body ->
                hitCount++
                val lang = body["locale"]!!.jsonObject["language"]!!.jsonPrimitive.content
                blockNext?.await()
                if (env.network.connection.value == Connection.NONE) {
                    throw HttpFailed(HttpFailed.Reason.OFFLINE)
                }
                FakeReply.text(
                    """{"rows":[{"title":"$version-$lang","items":[${trackJson("h1", "Track $version")}]}]}""",
                )
            }

            env.run {
                install(bridgePluginJs("home", version = 1, methods = listOf("browse")))

                val first = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), first.rows.map { it.title })
                assertEquals(1, hitCount)

                // 5 minutes later (under 10 min): served from cache without calling plugin.
                env.clock += 5 * MINUTE_MS
                val cached = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), cached.rows.map { it.title })
                assertEquals(1, hitCount)

                // Different language gets its own cache entry.
                env.locale = Locale("fr", "FR")
                settings.set(Preferences(language = "fr"))
                val french = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-fr"), french.rows.map { it.title })
                assertEquals(2, hitCount)

                // Back to English within 10 min: still cached.
                env.locale = Locale("en", "US")
                settings.set(Preferences(language = "en"))
                val backEn = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), backEn.rows.map { it.title })
                assertEquals(2, hitCount)
            }

            // Survives engine restart within the 10-minute window (proves `page` table
            // persistence).
            env.run {
                val persisted = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v1-en"), persisted.rows.map { it.title })
                assertEquals(2, hitCount)

                // Past 10 minutes: stale shown immediately with loading=true, then replaced.
                env.clock += 6 * MINUTE_MS
                version = "v2"
                val gate = CompletableDeferred<Unit>()
                blockNext = gate
                val seenPages = CopyOnWriteArrayList<Page>()
                val firstEmitted = CompletableDeferred<Unit>()
                val doneJob = async {
                    online
                        .page(Place.Home(Universe.MUSIC))
                        .onEach {
                            seenPages += it
                            firstEmitted.complete(Unit)
                        }
                        .first { !it.loading }
                }
                withTimeout(AWAIT_MS) { firstEmitted.await() }
                assertEquals(listOf("v1-en"), seenPages.first().rows.map { it.title })
                assertTrue(seenPages.first().loading)
                gate.complete(Unit)
                blockNext = null
                val fresh = withTimeout(AWAIT_MS) { doneJob.await() }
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
                version = "v3"
                install(bridgePluginJs("home", version = 2, methods = listOf("browse")))
                val afterUpdate = online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                assertEquals(listOf("v3-en"), afterUpdate.rows.map { it.title })

                version = "v4"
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
            var failDetails = false
            env.http.routeMethod("east", "search") {
                FakeReply.text(
                    """{"items":[{"id":"ea1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5}]}""",
                )
            }
            env.http.routeMethod("east", "details") {
                gate.await()
                if (failDetails) FakeReply.text("", status = 503)
                else
                    FakeReply.text(
                        """{"item":{"id":"ea1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":5},"description":"From East","content":{"items":[${trackJson("et1", "Lumiere")},${trackJson("et2", "Harbour Lights")}]}}""",
                    )
            }

            env.run {
                install(loadProvider("north"))
                // Save album from north, remove north, then install east so details must search
                // east.
                val northAlbum = searchDone("Low Tide").list.items.single { it.kind == Kind.ALBUM }
                library.save(listOf(northAlbum), true)
                plugins.remove("north")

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

                val seenDetails = CopyOnWriteArrayList<Details>()
                val firstReady = CompletableDeferred<Unit>()
                val doneJob = async {
                    library
                        .details(northAlbum)
                        .onEach {
                            seenDetails += it
                            firstReady.complete(Unit)
                        }
                        .first { !it.loading && it.description != null }
                }
                withTimeout(AWAIT_MS) { firstReady.await() }
                assertEquals(northAlbum.id, seenDetails.first().item.id)
                assertTrue(seenDetails.first().loading)
                gate.complete(Unit)
                val finalDet = withTimeout(AWAIT_MS) { doneJob.await() }
                assertFalse(finalDet.loading)
                assertEquals("From East", finalDet.description)
                assertEquals(2, finalDet.content.items.size)

                // If the plugin fails, local answer stays with the problem.
                failDetails = true
                val failedDet =
                    library.details(northAlbum).awaitFirst { !it.loading && it.problem != null }
                assertEquals(northAlbum.id, failedDet.item.id)
                assertEquals(Problem.UNAVAILABLE, failedDet.problem)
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
                plugins.order(listOf("empty-radio", "doubt-radio", "south"))

                player.playRadio(seed)
                val queue = player.queue.awaitFirst { it.entries.size > 1 }
                assertEquals(seed.id, queue.entries.first().item.id)
                val addedTitles = queue.entries.drop(1).map { it.item.title }
                assertTrue("Only in the South" in addedTitles)
                assertTrue("Should Never Run" !in addedTitles)
                assertEquals(0, env.http.callsTo("https://doubt-radio.example/radio").size)
            }
        }
}
