package org.vehicoule.engine.sharing

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.library.track
import org.vehicoule.engine.plugins.makePluginJs

/** Rules 2 and 3: a list is a copy of its titles, in a file when it is too long for a link. */
class SharedListsTest {
    private val phone = Phone()

    @AfterTest fun clean() = phone.close()

    /** A provider with one playlist of [total] titles, given [size] at a time. */
    private fun playlists(total: Int, size: Int, page: String = "") =
        makePluginJs(
            "lists",
            methods = listOf("search", "details"),
            body =
                """
                async search() {
                  return { items: [{ id: "pl", universe: "music", kind: "playlist", title: "Slow mornings" }] };
                },
                async details({ id, next }, host) {
                  const from = Number(next ?? 0);
                  await host.fetch("https://lists.example/" + id + "/" + from);
                  $page
                  const items = [];
                  for (let n = from; n < Math.min(from + $size, $total); n++) items.push({
                    id: "n" + n, universe: "music", kind: "track", title: "Song " + n,
                    creators: [{ name: "Ana Ferreira" }], durationMs: 100000 + n,
                  });
                  return {
                    item: next ? undefined : { id: "pl", universe: "music", kind: "playlist", title: "Slow mornings" },
                    content: { items, next: from + $size < $total ? String(from + $size) : undefined },
                  };
                },
                """
                    .trimIndent(),
        )

    private suspend fun LocalEngine.playlist(): Item =
        online.search("slow", Universe.MUSIC).first { !it.loading }.list.items.single()

    private fun asked() = phone.http.requests.map { it.url.substringAfterLast('/').toInt() }

    @Test
    fun `a list keeps its title, its order and the same track twice`() = runBlocking {
        phone.run {
            val (one, two, three) = example("playlist").items
            val list = library.createList(Universe.MUSIC, "Mine", listOf(two, one, two, three))
            val json = Json.parseToJsonElement(library.shareList(list).ok().text()).jsonObject
            assertEquals("Mine", json["t"]?.jsonPrimitive?.content)
            assertEquals(
                listOf(two, one, two, three).map { it.title },
                json.getValue("e").jsonArray.map {
                    it.jsonObject.getValue("t").jsonPrimitive.content
                },
            )
        }
    }

    @Test
    fun `an unknown list is not found`() = runBlocking {
        phone.run {
            assertEquals(
                Answer.Failed(Problem.NOT_FOUND),
                library.shareList(ItemId("not a list")),
            )
        }
    }

    @Test
    fun `an online playlist is sent as a list with every title of every page`() = runBlocking {
        phone.run {
            install(playlists(total = 250, size = 100))
            val received = receive(library.share(playlist()).ok())
            assertEquals("Slow mornings", received.title)
            assertEquals(List(250) { "Song $it" }, received.items.map { it.title })
            assertEquals(List(250) { 100_000L + it }, received.items.map { it.durationMs })
            assertEquals(listOf(0, 100, 200), asked())
        }
    }

    @Test
    fun `five hundred titles at most, and no page is asked after them`() = runBlocking {
        phone.run {
            install(playlists(total = 5_000, size = 150))
            val received = receive(library.share(playlist()).ok())
            assertEquals(List(500) { "Song $it" }, received.items.map { it.title })
            assertEquals(listOf(0, 150, 300, 450), asked())
        }
    }

    @Test
    fun `a playlist saved in the library still finds its titles after a restart`() = runBlocking {
        phone.run {
            install(playlists(total = 3, size = 100))
            library.save(listOf(playlist()), true)
        }
        phone.run {
            val saved =
                library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.PLAYLIST)).first {
                    it.isNotEmpty()
                }
            val received = receive(library.share(saved.single()).ok())
            assertEquals("Slow mornings", received.title)
            assertEquals(listOf("Song 0", "Song 1", "Song 2"), received.items.map { it.title })
        }
    }

    @Test
    fun `a page that cannot be had is an answer, not half a list`() = runBlocking {
        phone.run {
            install(
                playlists(
                    total = 250,
                    size = 100,
                    page =
                        "if (from > 0) throw Object.assign(new Error('x'), { code: 'unavailable' });",
                ),
            )
            assertEquals(Answer.Failed(Problem.UNAVAILABLE), library.share(playlist()))
            assertEquals(listOf(0, 100), asked())
        }
    }

    @Test
    fun `offline is an answer`() = runBlocking {
        phone.run {
            install(playlists(total = 250, size = 100))
            val playlist = playlist()
            phone.http.fallback = { throw HttpFailed(HttpFailed.Reason.OFFLINE) }
            assertEquals(Answer.Failed(Problem.OFFLINE), library.share(playlist))
        }
    }

    @Test
    fun `without the plugin it came from, a playlist cannot be sent`() = runBlocking {
        phone.run {
            install(playlists(total = 250, size = 100))
            val playlist = playlist()
            assertEquals("Slow mornings", receive(library.share(playlist).ok()).title)
            plugins.remove("lists")
            assertIs<Answer.Failed>(library.share(playlist))
        }
    }

    @Test
    fun `a playlist whose pages never end or bring nothing does not hold the app`() = runBlocking {
        phone.run {
            install(
                playlists(
                    total = 250,
                    size = 100,
                    page = "if (next) return { content: { items: [], next: '1' } };",
                ),
            )
            val shared = library.share(playlist())
            if (shared is Answer.Ok)
                assertTrue(receive(shared.value).items.all { it.title.startsWith("Song ") })
            assertTrue(asked().size in 2..500, "${asked().size} pages")
        }
    }

    /** Titles that do not compress, so that the length grows a little with each. */
    private fun noise(count: Int): List<Item> {
        val random = Random(7)
        return List(count) { n ->
            val title = String(CharArray(24) { 'a' + random.nextInt(26) })
            track("noise $n", title, listOf(Creator("Ana Ferreira")), durationMs = 100_000L + n)
        }
    }

    @Test
    fun `above two thousand characters it is a file with the same content`() = runBlocking {
        phone.run {
            val titles = noise(100)
            var links = 0
            for (count in titles.indices.drop(1)) {
                val items = titles.take(count)
                val list = library.createList(Universe.MUSIC, "Mine", items)
                when (val shared = library.shareList(list).ok()) {
                    is Shared.Link -> {
                        links++
                        assertTrue(shared.url.length <= 2_000, "${shared.url.length} characters")
                    }
                    is Shared.File -> {
                        // One title less was a link, so this one is just above.
                        assertEquals(count - 1, links)
                        val length = linkOf(shared.text()).length
                        assertTrue(length > 1_900, "a file for $length characters")
                        val received = library.receive(shared.bytes).ok()
                        assertEquals("Mine", received.title)
                        assertEquals(
                            items.map { it.described() },
                            received.items.map { it.described() },
                        )
                        return@run
                    }
                }
            }
            error("never a file")
        }
    }

    @Test
    fun `one item can need a file too, and stays one item`() = runBlocking {
        phone.run {
            val crowd = noise(150).map { Creator(it.title) }
            val item = track("crowd", "Everybody", crowd)
            val shared = assertIs<Shared.File>(library.share(item).ok())
            assertTrue("Everybody" in shared.name, shared.name)
            val received = library.receive(shared.bytes).ok()
            assertEquals(null, received.title)
            assertEquals(item.described(), received.items.single().described())
        }
    }

    @Test
    fun `the name of the file comes from the title and is safe everywhere`() = runBlocking {
        val titles =
            listOf(
                "Evenings",
                "../../Evenings\\a: \"b\" <c>|d?*\n\u0000\u202e",
                "/Evenings/",
                "///",
                "..",
                " ",
                "Evenings ".repeat(100),
                "帰り道".repeat(100),
            )
        phone.run {
            for (title in titles) {
                val list = library.createList(Universe.MUSIC, title, noise(100))
                val name = assertIs<Shared.File>(library.shareList(list).ok()).name
                assertTrue(name.endsWith(".vehicoule"), name)
                val stem = name.removeSuffix(".vehicoule")
                assertTrue(stem.isNotBlank(), "'$title' gave '$name'")
                assertFalse(name.startsWith("."), name)
                assertTrue(name.none { it in "/\\:*?\"<>|" || it.isISOControl() }, name)
                assertFalse('\u202e' in name, "a name written backwards")
                // What Linux and Android accept.
                assertTrue(name.encodeToByteArray().size <= 255, "${name.length} characters")
                if ("Evenings" in title) assertTrue("Evenings" in name, name)
            }
        }
    }
}
