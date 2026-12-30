package org.vehicoule.engine.online

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Status
import org.vehicoule.engine.Connection
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.ScriptGate

class OnlineRacesTest {
    private val env = OnlineHarness(Connection.NONE)
    private val track = sampleTrack("Silver Creek")
    private val json =
        """{"id":"s","universe":"music","kind":"track","title":"Silver Creek","creators":[{"name":"Ana Ferreira"}],"durationMs":200000}"""
    private val found = """{"items":[$json]}"""

    @AfterTest fun clean() = env.close()

    @Test
    fun `a tap overtakes rematch for the very same item`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        env.http.routeMethod("creek", "search") {
            if (entered.complete(Unit)) {
                release.await()
                FakeReply.text("""{"items":[]}""")
            } else FakeReply.text(found)
        }
        env.http.routeMethod("creek", "open") {
            FakeReply.text(openAudioJson("https://creek.example/item"))
        }
        env.run {
            library.like(track, true)
            install(bridgePluginJs("creek"))
            env.network.connection.value = Connection.FREE
            withTimeout(AWAIT_MS) { entered.await() }
            try {
                assertEquals(Status.PLAYING, playAndAwaitSettled(track).status)
            } finally {
                release.complete(Unit)
            }
            assertEquals(track.id, searchDone("Silver").list.items.single().id)
        }
    }

    @Test
    fun `a second background call cannot take the last place in its plugin`() = runBlocking {
        val gate = ScriptGate(3)
        val order = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        fun enter(label: String, background: Boolean) =
            async(start = CoroutineStart.UNDISPATCHED) {
                gate.withSlot("creek", background, AWAIT_MS) {
                    order += label
                    if (label == "first") release.await()
                    true
                }
            }
        val first = enter("first", true)
        val second = enter("second", true)
        val tap = enter("tap", false)
        release.complete(Unit)
        for (call in listOf(first, second, tap)) assertEquals(true, call.await())
        assertEquals(listOf("first", "tap", "second"), order)
    }

    @Test
    fun `replacing a file even at the same version interrupts its opening`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        env.http.routeMethod("creek", "open") {
            started.complete(Unit)
            awaitCancellation()
        }
        env.http.routeMethod("other", "search") { FakeReply.text(found) }
        env.http.routeMethod("other", "open") {
            FakeReply.text(openAudioJson("https://other.example/stream"))
        }
        env.run { sound ->
            install(bridgePluginJs("creek"))
            install(bridgePluginJs("other"))
            player.play(listOf(track.copy(source = Source("creek", "s"))))
            withTimeout(AWAIT_MS) { started.await() }
            install(bridgePluginJs("creek", methods = listOf("open")))
            player.state.awaitFirst { it.status == Status.PLAYING }
            assertEquals("https://other.example/stream", sound.loads.single().media.location)
        }
    }

    @Test
    fun `an obsolete answer cannot undo a refusal or a different choice`() = runBlocking {
        env.http.routeMethod("creek", "search") {
            FakeReply.text(found.replace("200000", "205000"))
        }
        val a = track.copy(id = ItemId("first"))
        val b = track.copy(id = ItemId("second"))
        env.run {
            install(bridgePluginJs("creek"))
            library.save(listOf(a, b), true)
            for (item in listOf(a, b)) assertEquals(
                Problem.NOT_FOUND,
                playAndAwaitSettled(item).problem,
            )
            val choices = library.questions.awaitFirst { it.size == 2 }
            val pick = choices.first().choices.single()
            library.answer(a.id, null)
            library.answer(a.id, pick)
            library.answer(b.id, pick)
            library.answer(b.id, pick.copy(source = Source("creek", "wrong")))
        }
        env.run {
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(a).problem)
            assertTrue(env.http.callsTo("https://creek.example/open").isEmpty())
            assertEquals(b.id, searchDone("Creek").list.items.single().id)
        }
    }

    @Test
    fun `a user correction during opening wins over the automatic match`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        env.http.routeMethod("creek", "search") {
            FakeReply.text(found.replace("200000", "205000"))
        }
        env.http.routeMethod("creek", "open") { body ->
            val id = body.getValue("arg").jsonObject.getValue("id").jsonPrimitive.content
            if (id == "auto") {
                started.complete(Unit)
                release.await()
            }
            FakeReply.text(openAudioJson("https://creek.example/$id"))
        }
        env.run { sound ->
            install(bridgePluginJs("creek"))
            library.like(track, true)
            assertEquals(Problem.NOT_FOUND, playAndAwaitSettled(track).problem)
            val chosen = library.questions.awaitFirst { it.isNotEmpty() }.single().choices.single()
            plugins.remove("creek")
            env.http.routeMethod("creek", "search") {
                FakeReply.text(found.replace("\"s\"", "\"auto\""))
            }
            install(bridgePluginJs("creek", version = 2))
            player.play(listOf(track))
            try {
                withTimeout(AWAIT_MS) { started.await() }
                library.answer(track.id, chosen)
            } finally {
                release.complete(Unit)
            }
            player.state.awaitFirst { it.status == Status.PLAYING }
            assertEquals("https://creek.example/s", sound.loads.single().media.location)
        }
    }

    @Test
    fun `a shared source in details cannot move a like to its other owner`() = runBlocking {
        env.http.routeMethod("creek", "search") { FakeReply.text(found) }
        env.http.routeMethod("creek", "details") { FakeReply.text("""{"item":$json}""") }
        val one = track.copy(id = ItemId("a"), source = Source("old", "one"))
        val two = track.copy(id = ItemId("b"), source = Source("old", "two"))
        env.run {
            install(bridgePluginJs("creek", methods = listOf("details", "search")))
            library.save(listOf(one, two), true)
            for (item in listOf(one, two)) {
                val given = library.details(item).awaitFirst { !it.loading }
                assertEquals(item.id, given.item.id)
                if (item == two) library.like(given.item, true)
            }
            assertEquals(2, env.http.callsTo("https://creek.example/details").size)
            assertEquals(setOf(two.id), library.marks.awaitFirst { it.liked.isNotEmpty() }.liked)
        }
    }

    @Test
    fun `a missing lyrics answer arriving last cannot erase the words`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        env.http.routeMethod("creek", "lyrics") {
            if (started.complete(Unit)) {
                finish.await()
                FakeReply.text("[]")
            } else
                FakeReply.text(
                    """[{"title":"Silver Creek","creators":["Ana Ferreira"],"durationMs":200000,"plain":"Birds over the reed beds"}]""",
                )
        }
        env.run {
            install(bridgePluginJs("creek", methods = listOf("lyrics")))
            library.like(track, true)
            val slow = async { online.lyrics(track) }
            try {
                withTimeout(AWAIT_MS) { started.await() }
                assertIs<Answer.Ok<Lyrics>>(online.lyrics(track))
            } finally {
                finish.complete(Unit)
            }
            slow.await()
            assertEquals(Answer.Ok(Lyrics.Plain("Birds over the reed beds")), online.lyrics(track))
            assertEquals(2, env.http.requests.size)
        }
    }

    @Test
    fun `a failed search is not an empty list for each of five thousand tracks`() = runBlocking {
        val attempts = AtomicInteger()
        val fourth = CompletableDeferred<Unit>()
        env.http.routeMethod("closed", "search") {
            attempts.incrementAndGet()
            FakeReply.text("", status = 404)
        }
        env.http.routeMethod("other", "search") {
            if (it.likeTitle() == "Marsh 4") {
                fourth.complete(Unit)
                awaitCancellation()
            }
            FakeReply.text("""{"items":[]}""")
        }
        env.run {
            library.save(List(5_000) { sampleTrack("Marsh $it") }, true)
            install(bridgePluginJs("closed"))
            install(bridgePluginJs("other"))
            env.network.connection.value = Connection.FREE
            withTimeout(AWAIT_MS) { fourth.await() }
            assertEquals(3, attempts.get())
        }
    }

    @Test
    fun `an unsaved album shares discovery and a cancelled owner frees its waiter`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val album = sampleAlbum("Amber Rill")
        val item =
            """{"id":"a","universe":"music","kind":"album","title":"Amber Rill","count":10,"creators":[{"name":"Ana Ferreira"}]}"""
        env.http.routeMethod("creek", "search") {
            if (started.complete(Unit)) awaitCancellation()
            FakeReply.text("""{"items":[$item]}""")
        }
        env.http.routeMethod("creek", "details") {
            FakeReply.text("""{"item":$item,"description":"the rill"}""")
        }
        env.run {
            install(bridgePluginJs("creek", methods = listOf("search", "details")))
            val first = async { library.details(album).awaitFirst { !it.loading } }
            withTimeout(AWAIT_MS) { started.await() }
            val others = List(3) { async { library.details(album).awaitFirst { !it.loading } } }
            first.cancelAndJoin()
            for (result in others) assertEquals("the rill", result.await().description)
            assertEquals(2, env.http.callsTo("https://creek.example/search").size)
        }
    }
}
