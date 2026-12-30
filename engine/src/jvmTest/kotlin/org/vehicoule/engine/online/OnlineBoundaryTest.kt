package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Next
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.FakeReply

class OnlineBoundaryTest {
    private val env = OnlineHarness()
    private val home = Place.Home(Universe.MUSIC)
    private val album = sampleAlbum("Moss Lantern").copy(source = Source("moss", "a"))
    private val valid = """{"id":"a","universe":"music","kind":"album","title":"Moss Lantern"}"""
    private val track = """{"id":"t","universe":"music","kind":"track","title":"Soft Bough"}"""
    private val film = """{"id":"f","universe":"video","kind":"film","title":"Reed Pond"}"""
    private val bad = film.replace("video", "music")

    @AfterTest fun clean() = env.close()

    @Test
    fun `details cannot relabel a different item or mix unrelated kinds into an album`() =
        runBlocking {
            env.run {
                install(bridgePluginJs("moss", methods = listOf("details")))
                for (other in listOf(film, track, valid.replace("\"a\"", "\"z\""))) {
                    env.http.routeMethod("moss", "details") {
                        FakeReply.text("""{"item":$other}""")
                    }
                    val rejected = library.details(album).awaitFirst { !it.loading }
                    assertEquals(Problem.PLUGIN_FAILED, rejected.problem)
                    assertEquals(album, rejected.item)
                }
                env.http.routeMethod("moss", "details") {
                    FakeReply.text(
                        """{"item":$valid,"content":{"items":[$track,$film,$valid,$bad],"next":"n"},"rows":[{"title":"Nearby","items":[$track,$film,$bad]}]}""",
                    )
                }
                val details = library.details(album).awaitFirst { !it.loading }
                assertEquals("Soft Bough", details.content.items.single().title)
                assertEquals("Soft Bough", details.rows.single().items.single().title)
                val more = assertIs<Answer.Ok<*>>(online.more(assertNotNull(details.content.next)))
                assertEquals(
                    details.content.items,
                    (more.value as org.vehicoule.api.ItemList).items,
                )
            }
        }

    @Test
    fun `a later not found never masks an earlier problem in lyrics or details`() = runBlocking {
        env.run {
            for ((id, status) in listOf("moss" to 503, "fen" to 404)) {
                install(bridgePluginJs(id, methods = listOf("search", "details", "lyrics")))
                env.http.routeMethod(id, "search") {
                    FakeReply.text(
                        """{"items":[{"id":"a","title":"Moss Lantern","universe":"music","kind":"album","creators":[{"name":"Ana Ferreira"}],"count":10}]}""",
                    )
                }
                for (method in listOf("details", "lyrics")) env.http.routeMethod(id, method) {
                    FakeReply.text("", status = status)
                }
            }
            assertEquals(
                Problem.UNAVAILABLE,
                library.details(album.copy(source = null)).awaitFirst { !it.loading }.problem,
            )
            assertEquals(
                Answer.Failed(Problem.UNAVAILABLE),
                online.lyrics(sampleTrack("Light Pine")),
            )
        }
    }

    @Test
    fun `foreign and obsolete cursors never call a replacement plugin`() = runBlocking {
        env.http.routeMethod("moss", "search") {
            FakeReply.text("""{"items":[$track,$bad],"next":"p2"}""")
        }
        env.run {
            install(bridgePluginJs("moss"))
            val result = searchDone("soft")
            assertEquals("Soft Bough", result.list.items.single().title)
            val next = assertNotNull(result.list.next)
            install(bridgePluginJs("moss", version = 2))
            val forged =
                """{"what":"SEARCH","universe":"MUSIC","rest":[{"plugin":"moss","next":"p2"}]}"""
            for (token in
                listOf(
                    next,
                    Next(forged),
                    Next("[".repeat(4_000_001)),
                    Next(forged.replace("p2", "x".repeat(50_001))),
                )) {
                assertIs<Answer.Failed>(online.more(token))
                assertIs<Answer.Failed>(online.morePage(token))
            }
            assertEquals(1, env.http.requests.size)
        }
    }

    @Test
    fun `a category only page can continue and a file address is never cached as its cursor`() =
        runBlocking {
            env.http.routeMethod("moss", "browse") {
                FakeReply.text(
                    """{"rows":[],"categories":[{"id":"x","title":"Gold"}],"next":"https://moss.example/stream"}""",
                )
            }
            env.run {
                install(bridgePluginJs("moss", methods = listOf("browse")))
                repeat(2) { assertNotNull(online.page(home).awaitFirst { !it.loading }.next) }
                assertEquals(2, env.http.requests.size)
            }
        }

    @Test
    fun `a doubtful duration cannot attach lyrics to the library item`() = runBlocking {
        env.http.routeMethod("moss", "lyrics") {
            FakeReply.text(
                """[{"title":"June Glow","creators":["Ana Ferreira"],"durationMs":206000,"plain":"Not this version"}]""",
            )
        }
        env.run {
            install(bridgePluginJs("moss", methods = listOf("lyrics")))
            val wanted = sampleTrack("June Glow")
            library.like(wanted, true)
            assertEquals(Answer.Failed(Problem.NOT_FOUND), online.lyrics(wanted))
        }
    }

    @Test
    fun `a file address in a category or row cannot reach the cache`() = runBlocking {
        env.run {
            install(bridgePluginJs("moss", methods = listOf("browse")))
            val file = "https://moss.example/file"
            for (reply in
                listOf(
                    """{"rows":[],"categories":[{"id":"$file","title":"Meadow"}]}""",
                    """{"rows":[{"title":"Lake","items":[],"more":"$file"}]}""",
                )) {
                env.http.routeMethod("moss", "browse") { FakeReply.text(reply) }
                env.http.clearRecorded()
                repeat(2) { online.page(home).awaitFirst { !it.loading } }
                assertEquals(2, env.http.requests.size)
            }
        }
    }

    @Test
    fun `repeated stamps cannot multiply plain text beyond the lyrics budget`() {
        val repeated = "[00:04]".repeat(4_000) + "f".repeat(100_000)
        val lines = assertNotNull(parseLrc(repeated)).lines
        assertTrue(lines.sumOf { it.text.length } <= 256 * 1024)
    }
}
