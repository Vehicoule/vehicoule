package org.vehicoule.engine.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Page
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.itemId

class PluginAnswersTest {
    private fun runner(http: FakeHttp = FakeHttp()) = PluginRunner(http, { Locale("fr", "FR") })

    private fun plugin(id: String, hosts: List<String>, methods: List<String>, body: String) =
        Plugin(
            id,
            makePluginJs(id = id, methods = methods, hosts = hosts, body = body),
            hosts,
        )

    @Test
    fun `drops items missing id, title, known universe, or known kind without failing the list`() =
        runBlocking {
            val p =
                plugin(
                    "check",
                    listOf("check.example"),
                    listOf("search"),
                    """
                    async search() {
                      return {
                        items: [
                          { id: "ok1", universe: "music", kind: "track", title: "First" },
                          { universe: "music", kind: "track", title: "No Id" },
                          { id: "", universe: "music", kind: "track", title: "Empty Id" },
                          { id: "x1", universe: "music", kind: "track" },
                          { id: "x2", universe: "music", kind: "track", title: "" },
                          { id: "x3", universe: "podcast", kind: "track", title: "Bad Universe" },
                          { id: "x4", universe: "music", kind: "widget", title: "Bad Kind" },
                          42,
                          null,
                          { id: "ok2", universe: "books", kind: "book", title: "Second" },
                        ],
                      };
                    }
                    """
                        .trimIndent(),
                )
            val result = assertIs<Answer.Ok<ItemList>>(runner().search(p, SearchQuery("q")))
            assertEquals(listOf("First", "Second"), result.value.items.map { it.title })
        }

    @Test
    fun `ignores unknown fields and treats wrong optional values as absent`() = runBlocking {
        val p =
            plugin(
                "opt",
                listOf("opt.example"),
                listOf("search"),
                """
                async search() {
                  return {
                    unknownTop: { a: 1 },
                    next: 999,
                    items: [{
                      id: "1",
                      universe: "music",
                      kind: "track",
                      title: "Clean",
                      extraField: "ignored",
                      section: "not-a-section",
                      year: "2020",
                      durationMs: "long",
                      explicit: "yes",
                      number: "one",
                      group: true,
                      count: [],
                      cover: 123,
                      parent: 42,
                      creators: "bad",
                      codes: { isrc: 123, upc: "001122334455" },
                    }],
                  };
                }
                """
                    .trimIndent(),
            )
        val result = assertIs<Answer.Ok<ItemList>>(runner().search(p, SearchQuery("q")))
        assertNull(result.value.next)
        val item = result.value.items.single()
        assertEquals("Clean", item.title)
        assertNull(item.section)
        assertNull(item.year)
        assertNull(item.durationMs)
        assertNull(item.explicit)
        assertNull(item.number)
        assertNull(item.group)
        assertNull(item.count)
        assertNull(item.cover)
        assertNull(item.parent)
        assertEquals(emptyList(), item.creators)
        assertEquals(Codes(upc = "001122334455"), item.codes)
    }

    @Test
    fun `cuts long text at 1000, descriptions at 20000, lyrics at 200000, and strips control characters`() =
        runBlocking {
            val p =
                plugin(
                    "text",
                    listOf("text.example"),
                    listOf("search", "details", "lyrics"),
                    """
                    async search() {
                      return {
                        items: [
                          {
                            id: "1",
                            universe: "music",
                            kind: "track",
                            title: "x".repeat(1500),
                            creators: [{ name: "y".repeat(1200) }],
                          },
                          {
                            id: "2",
                            universe: "music",
                            kind: "track",
                            title: "Hi\u0000\u0007\u001bThere",
                            creators: [{ name: "By\u0001Me" }],
                          },
                        ],
                      };
                    },
                    async details({ id }) {
                      const desc = id === "long" ? "d".repeat(25000) : "Desc\u0000\u0007Ok";
                      return {
                        item: { id, universe: "music", kind: "album", title: "Album" },
                        description: desc,
                      };
                    },
                    async lyrics() {
                      return [
                        {
                          title: "Long",
                          creators: ["Artist"],
                          synced: "[00:01.00]Line 1\n" + "s".repeat(250000),
                          plain: "p".repeat(250000),
                        },
                        {
                          title: "Ctrl",
                          creators: ["Artist"],
                          synced: "[00:01.00]Hi\u0000\n[00:02.00]Bye",
                          plain: "Plain\u0007Text",
                        },
                      ];
                    }
                    """
                        .trimIndent(),
                )
            val r = runner()
            val items = assertIs<Answer.Ok<ItemList>>(r.search(p, SearchQuery("q"))).value.items
            assertEquals(1_000, items[0].title.length)
            assertEquals(1_000, items[0].creators.single().name.length)
            assertEquals("HiThere", items[1].title)
            assertEquals("ByMe", items[1].creators.single().name)

            fun album(id: String) =
                Item(
                    itemId(Source("text", id)),
                    Universe.MUSIC,
                    Kind.ALBUM,
                    "Album",
                    source = Source("text", id),
                )
            val longDetails = assertIs<Answer.Ok<Details>>(r.details(p, album("long"))).value
            assertEquals(20_000, checkNotNull(longDetails.description).length)
            val ctrlDetails = assertIs<Answer.Ok<Details>>(r.details(p, album("ctrl"))).value
            assertEquals("DescOk", ctrlDetails.description)

            val lyrics = assertIs<Answer.Ok<List<FoundLyrics>>>(r.lyrics(p, items[0])).value
            assertEquals(200_000, checkNotNull(lyrics[0].synced).length)
            assertEquals(200_000, checkNotNull(lyrics[0].plain).length)
            assertTrue('\n' in checkNotNull(lyrics[1].synced))
            assertFalse('\u0000' in checkNotNull(lyrics[1].synced))
            assertEquals("PlainText", lyrics[1].plain)
        }

    @Test
    fun `a long list, page or book is kept whole`() = runBlocking {
        val p =
            plugin(
                "long",
                listOf("long.example"),
                listOf("search", "browse", "open"),
                """
                async search() {
                  const items = Array.from({ length: 600 }, (_, i) => ({
                    id: "t" + i,
                    universe: "music",
                    kind: "track",
                    title: "Track " + i,
                  }));
                  return { items };
                },
                async browse() {
                  const rows = Array.from({ length: 70 }, (_, i) => ({
                    title: "Row " + i,
                    items: [{ id: "r" + i, universe: "music", kind: "track", title: "Item " + i }],
                  }));
                  const categories = Array.from({ length: 250 }, (_, i) => ({
                    id: "c" + i,
                    title: "Cat " + i,
                  }));
                  return { rows, categories };
                },
                async open() {
                  return { files: Array.from({ length: 600 }, (_, i) => ({
                    url: "https://long.example/" + i,
                    mime: "image/jpeg",
                    role: "page",
                  })) };
                }
                """
                    .trimIndent(),
            )
        val r = runner()
        val list = assertIs<Answer.Ok<ItemList>>(r.search(p, SearchQuery("q"))).value
        assertEquals(List(600) { "Track $it" }, list.items.map { it.title })

        val page = assertIs<Answer.Ok<Page>>(r.browse(p, At.Explore, Universe.MUSIC)).value
        assertEquals(70, page.rows.size)
        assertEquals(250, page.categories.size)

        val book = assertIs<Answer.Ok<Opened>>(r.open(p, "b", Kind.CHAPTER)).value
        assertEquals(List(600) { "https://long.example/$it" }, book.files.map { it.url })
    }

    @Test
    fun `keeps the first item when a list has duplicate IDs`() = runBlocking {
        val p =
            plugin(
                "dedup",
                listOf("dedup.example"),
                listOf("search"),
                """
                async search() {
                  return {
                    items: [
                      { id: "a", universe: "music", kind: "track", title: "First A" },
                      { id: "b", universe: "music", kind: "track", title: "Only B" },
                      { id: "a", universe: "music", kind: "track", title: "Second A" },
                    ],
                  };
                }
                """
                    .trimIndent(),
            )
        val list = assertIs<Answer.Ok<ItemList>>(runner().search(p, SearchQuery("q"))).value
        assertEquals(listOf("First A", "Only B"), list.items.map { it.title })
    }

    @Test
    fun `drops negative or absurd durations, numbers, and years`() = runBlocking {
        val thirtyDaysMs = 30L * 24 * 3600 * 1000
        val p =
            plugin(
                "bounds",
                listOf("bounds.example"),
                listOf("search"),
                """
                async search() {
                  return {
                    items: [
                      {
                        id: "neg",
                        universe: "music",
                        kind: "track",
                        title: "Negative",
                        durationMs: -1,
                        number: -1,
                        group: -2,
                        count: -3,
                        year: -1,
                      },
                      {
                        id: "big",
                        universe: "music",
                        kind: "track",
                        title: "Absurd",
                        durationMs: ${thirtyDaysMs + 1},
                        number: 100001,
                        group: 100001,
                        count: 100001,
                        year: 10000,
                      },
                      {
                        id: "ok",
                        universe: "music",
                        kind: "track",
                        title: "Valid",
                        durationMs: $thirtyDaysMs,
                        number: 100000,
                        group: 2,
                        count: 12,
                        year: 2024,
                      },
                    ],
                  };
                }
                """
                    .trimIndent(),
            )
        val items = assertIs<Answer.Ok<ItemList>>(runner().search(p, SearchQuery("q"))).value.items
        val neg = items[0]
        assertNull(neg.durationMs)
        assertNull(neg.number)
        assertNull(neg.group)
        assertNull(neg.count)
        assertNull(neg.year)

        val big = items[1]
        assertNull(big.durationMs)
        assertNull(big.number)
        assertNull(big.group)
        assertNull(big.count)
        assertNull(big.year)

        val ok = items[2]
        assertEquals(thirtyDaysMs, ok.durationMs)
        assertEquals(100_000, ok.number)
        assertEquals(2, ok.group)
        assertEquals(12, ok.count)
        assertEquals(2024, ok.year)
    }

    @Test
    fun `drops covers and open files not on https over the plugin hosts, and open with none left is UNAVAILABLE`() =
        runBlocking {
            val hosts = listOf("media.alpha.example", "*.cdn.alpha.example")
            val p =
                plugin(
                    "alpha",
                    hosts,
                    listOf("search", "open"),
                    """
                    async search() {
                      return {
                        items: [
                          {
                            id: "1",
                            universe: "music",
                            kind: "track",
                            title: "Both Good",
                            cover: { url: "https://media.alpha.example/big.jpg", small: "https://img.cdn.alpha.example/small.jpg" },
                          },
                          {
                            id: "2",
                            universe: "music",
                            kind: "track",
                            title: "Bad Small",
                            cover: { url: "https://media.alpha.example/big.jpg", small: "https://other.example/small.jpg" },
                          },
                          {
                            id: "3",
                            universe: "music",
                            kind: "track",
                            title: "Http Cover",
                            cover: { url: "http://media.alpha.example/big.jpg" },
                          },
                          {
                            id: "4",
                            universe: "music",
                            kind: "track",
                            title: "Other Host",
                            cover: { url: "https://other.example/big.jpg" },
                          },
                          {
                            id: "5",
                            universe: "music",
                            kind: "track",
                            title: "Ip Cover",
                            cover: { url: "https://127.0.0.1/big.jpg" },
                          },
                        ],
                      };
                    },
                    async open({ id }) {
                      if (id === "mixed") {
                        return {
                          files: [
                            { url: "https://other.example/bad.mp3", mime: "audio/mpeg", role: "media" },
                            { url: "http://media.alpha.example/http.mp3", mime: "audio/mpeg", role: "media" },
                            { url: "https://s1.cdn.alpha.example/good.mp3", mime: "audio/mpeg", role: "media", bitrate: 320 },
                          ],
                          expiresAt: 1900000000000,
                          reading: "rtl",
                          skip: [
                            { part: "intro", fromMs: 0, toMs: 15000 },
                            { part: "other", fromMs: 90000, toMs: 99000 },
                            { part: "advert", fromMs: 100000, toMs: 101000 },
                            { part: "other", fromMs: 9000, toMs: 9000 },
                          ],
                        };
                      }
                      return {
                        files: [
                          { url: "https://other.example/bad.mp3", mime: "audio/mpeg", role: "media" },
                          { url: "http://media.alpha.example/bad.mp3", mime: "audio/mpeg", role: "media" },
                        ],
                      };
                    }
                    """
                        .trimIndent(),
                )
            val r = runner()
            val items = assertIs<Answer.Ok<ItemList>>(r.search(p, SearchQuery("q"))).value.items
            assertEquals(
                Cover(
                    "https://media.alpha.example/big.jpg",
                    "https://img.cdn.alpha.example/small.jpg",
                ),
                items[0].cover,
            )
            assertEquals(Cover("https://media.alpha.example/big.jpg", null), items[1].cover)
            assertNull(items[2].cover)
            assertNull(items[3].cover)
            assertNull(items[4].cover)

            val mixed = assertIs<Answer.Ok<Opened>>(r.open(p, "mixed", Kind.TRACK)).value
            assertEquals(1, mixed.files.size)
            assertEquals("https://s1.cdn.alpha.example/good.mp3", mixed.files.single().url)
            assertEquals(Role.MEDIA, mixed.files.single().role)
            assertEquals(320, mixed.files.single().bitrate)
            assertEquals(1_900_000_000_000L, mixed.expiresAtMs)
            assertEquals("rtl", mixed.reading)
            assertEquals(
                listOf(Skip("intro", 0, 15_000), Skip("other", 90_000, 99_000)),
                mixed.skip,
            )

            assertEquals(Answer.Failed(Problem.UNAVAILABLE), r.open(p, "none", Kind.TRACK))
        }
}
