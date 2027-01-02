package org.vehicoule.engine.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Page
import org.vehicoule.api.Parent
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.itemId

class PluginMappingTest {
    private val north =
        Plugin("north", loadProvider("north"), listOf("north.example", "*.north.example"))
    private val south = Plugin("south", loadProvider("south"), listOf("south.example"))

    private fun runner(http: FakeHttp = FakeHttp()) = PluginRunner(http, { Locale("fr", "FR") })

    @Test
    fun `sets Source and computed ItemId on items, creators with id, and parents with id`() =
        runBlocking {
            val r = runner()

            val northTrack =
                assertIs<Answer.Ok<ItemList>>(r.search(north, SearchQuery("lumiere")))
                    .value
                    .items
                    .single()
            val trackSource = Source("north", "t1")
            assertEquals(trackSource, northTrack.source)
            assertEquals(itemId(trackSource), northTrack.id)

            val creatorSource = Source("north", "person:Ana Ferreira")
            assertEquals(
                listOf(Creator("Ana Ferreira", itemId(creatorSource), creatorSource)),
                northTrack.creators,
            )

            val parentSource = Source("north", "a1")
            assertEquals(
                Parent("Low Tide", itemId(parentSource), parentSource),
                northTrack.parent,
            )

            // Creators without id keep null person and null source.
            val southTrack =
                assertIs<Answer.Ok<ItemList>>(r.search(south, SearchQuery("lumiere")))
                    .value
                    .items
                    .single()
            assertEquals(Source("south", "77"), southTrack.source)
            assertEquals(itemId(Source("south", "77")), southTrack.id)
            assertEquals(listOf(Creator("Ana Ferreira", null, null)), southTrack.creators)
            assertNull(southTrack.parent)
        }

    @Test
    fun `maps Category and Row more to Place Inside with universe, title, and Source`() =
        runBlocking {
            val page =
                assertIs<Answer.Ok<Page>>(runner().browse(north, At.Home, Universe.MUSIC)).value
            val row = page.rows.single()
            assertEquals(
                Place.Inside(Universe.MUSIC, "New in the North", Source("north", "everything")),
                row.more,
            )
            val category = page.categories.single()
            assertEquals(
                Place.Inside(Universe.MUSIC, "Calm", Source("north", "calm")),
                category.place,
            )
        }

    @Test
    fun `details without item in a first answer fails with PLUGIN_FAILED`() = runBlocking {
        val code =
            makePluginJs(
                id = "noitem",
                methods = listOf("details"),
                hosts = listOf("noitem.example"),
                body = """async details() { return { description: "missing item" }; }""",
            )
        val p = Plugin("noitem", code, listOf("noitem.example"))
        val asked =
            Item(
                itemId(Source("noitem", "a1")),
                Universe.MUSIC,
                Kind.ALBUM,
                "Asked",
                source = Source("noitem", "a1"),
            )
        assertEquals(Answer.Failed(Problem.PLUGIN_FAILED), runner().details(p, asked))
    }

    @Test
    fun `details with next keeps the asked item and loads the remaining content`() = runBlocking {
        val asked =
            Item(
                itemId(Source("north", "a1")),
                Universe.MUSIC,
                Kind.ALBUM,
                "Low Tide",
                source = Source("north", "a1"),
            )
        val r = runner()
        val first = assertIs<Answer.Ok<Details>>(r.details(north, asked)).value
        assertEquals("Low Tide", first.item.title)
        assertEquals(2, first.content.items.size)
        val next = checkNotNull(first.content.next)

        // north.js omits `item` when `next` is given; Details.item must be `asked`.
        val second = assertIs<Answer.Ok<Details>>(r.details(north, asked, next = next)).value
        assertEquals(asked, second.item)
        assertEquals(2, second.content.items.size)
        assertEquals(
            listOf("Harbour Lights (Live)", "帰り道"),
            second.content.items.map { it.title },
        )
    }

    @Test
    fun `runs all six contract methods against north and south providers`() = runBlocking {
        val fake = FakeHttp()
        fake.routeText(
            "https://api.north.example/open/t1",
            """{"files":[{"url":"https://north.example/t1.mp3","mime":"audio/mpeg","role":"media"}]}""",
        )
        val r = runner(fake)

        val searched =
            assertIs<Answer.Ok<ItemList>>(
                    r.search(north, SearchQuery("harbour", kinds = setOf(Kind.TRACK))),
                )
                .value
        assertEquals(2, searched.items.size)

        val inside =
            assertIs<Answer.Ok<Page>>(r.browse(north, At.Inside("everything"), Universe.VIDEO))
                .value
        assertEquals(2, inside.rows.single().items.size)

        val radio = assertIs<Answer.Ok<ItemList>>(r.radio(north, "t1", Kind.TRACK)).value
        assertEquals(4, radio.items.size)

        val openedNorth = assertIs<Answer.Ok<Opened>>(r.open(north, "t1", Kind.TRACK)).value
        assertEquals("https://north.example/t1.mp3", openedNorth.files.single().url)

        val openedSouth = assertIs<Answer.Ok<Opened>>(r.open(south, "77", Kind.TRACK)).value
        assertEquals("https://south.example/77.mp3", openedSouth.files.single().url)

        val track = searched.items.first()
        val lyrics = assertIs<Answer.Ok<List<FoundLyrics>>>(r.lyrics(north, track)).value
        assertTrue(checkNotNull(lyrics.single().synced).contains("Première ligne"))
    }

    @Test
    fun `more of a row is checked like the ID of a category`() {
        val plugin = Plugin("sly", "", listOf("sly.example"))
        for (more in listOf("one\\ntwo", "a".repeat(1_000_000))) {
            val answer = """{"rows":[{"title":"Row","items":[],"more":"$more"}]}"""
            val page =
                checkNotNull(parsePage(Json.parseToJsonElement(answer), plugin, Universe.MUSIC))
            assertNull(page.rows.single().more, "accepted: ${more.take(10)}, ${more.length}")
        }
    }

    @Test
    fun `a plugin never receives the IDs of another one`() =
        runBlocking<Unit> {
            val track = Source("other", "track-9")
            val artist = Source("other", "artist-9")
            val album = Source("other", "album-9")
            val item =
                Item(
                    itemId(track),
                    Universe.MUSIC,
                    Kind.TRACK,
                    "Song",
                    creators = listOf(Creator("Ana", itemId(artist), artist)),
                    parent = Parent("Album", itemId(album), album),
                    source = track,
                )
            val body =
                """
                async search(q) {
                  return { items: [
                    { id: "1", universe: "music", kind: "track", title: JSON.stringify(q.like) },
                  ] };
                }
                """
                    .trimIndent()
            val plugin = Plugin("mine", makePluginJs("mine", body = body), listOf("mine.example"))
            val runner = PluginRunner(FakeHttp(), { Locale("en", "US") })
            val answer =
                assertIs<Answer.Ok<ItemList>>(
                    runner.search(plugin, SearchQuery("Song", like = item)),
                )
            val received = answer.value.items.single().title
            assertFalse("artist-9" in received || "album-9" in received, received)
        }
}
