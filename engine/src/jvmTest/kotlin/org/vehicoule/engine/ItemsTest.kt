package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables

class ItemsTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()
    private val database = Database(File(folder, "library.db").path)

    @AfterTest
    fun clean() {
        runBlocking { database.close() }
        folder.deleteRecursively()
    }

    private val artist = Source("north", "person:Ana")
    private val album = Source("north", "a1")
    private val full =
        found(
            "t1",
            "Lumière",
            creators = listOf(Creator("Ana Ferreira", itemId(artist), artist), Creator("Someone")),
            durationMs = 201_000,
            cover = Cover("https://north.example/big.jpg", "https://north.example/small.jpg"),
            codes = Codes(isrc = "ZZNOR2600001"),
            parent = Parent("Low Tide", itemId(album), album),
            number = 1,
            explicit = false,
        )

    @Test
    fun `what goes in comes out, its source aside`() = test {
        val id = keep(full)
        val back = items(listOf(id)).single()
        val shown =
            full.copy(
                source = null,
                creators = full.creators.map { it.copy(source = null) },
                parent = full.parent?.copy(source = null),
            )
        assertEquals(shown, back)
    }

    @Test
    fun `the artist and the album can be opened`() = test {
        keep(full)
        val (person, record) = items(listOf(itemId(artist), itemId(album)))
        assertEquals(Kind.PERSON to "Ana Ferreira", person.kind to person.title)
        assertEquals(Kind.ALBUM to "Low Tide", record.kind to record.title)
        assertEquals(itemId(album).value, sourceQueries.itemOf("north", "a1").executeAsOne())
    }

    @Test
    fun `a shorter answer never replaces a complete one`() = test {
        val id = keep(full)
        keep(
            found(
                "t1",
                "lumiere",
                creators = listOf(Creator("ana")),
                cover = Cover("https://north.example/other.jpg"),
            ),
        )
        val back = items(listOf(id)).single()
        assertEquals("Lumière", back.title)
        assertEquals(listOf("Ana Ferreira", "Someone"), back.creators.map { it.name })
        assertEquals(full.cover, back.cover)
    }

    @Test
    fun `a complete answer fills a short one`() = test {
        val id = keep(found("t1", "Lumière"))
        keep(full)
        val back = items(listOf(id)).single()
        assertEquals(201_000, back.durationMs)
        assertEquals("ZZNOR2600001", back.codes.isrc)
        assertEquals("Low Tide", back.parent?.title)
        assertEquals(
            listOf("Lumière"),
            itemQueries.searchTitles("ferreira tide", 5).executeAsList(),
        )
    }

    @Test
    fun `a source found for an older item leads to that item`() = test {
        val mine = keep(Item(ItemId("mine"), Universe.MUSIC, Kind.TRACK, "Lumière"))
        sourceQueries.put("north", "t1", mine.value, "match")
        assertEquals(mine, keep(full))
    }

    @Test
    fun `a source taken from its item starts a new one`() = test {
        val first = keep(full)
        clearSources(first)
        val second = keep(full)
        assertNotEquals(first, second)
        assertEquals(second, keep(full))
        assertEquals(2, items(listOf(first, second)).size)
    }

    @Test
    fun `a file whose tags changed says everything again`() = test {
        val id = keep(full)
        rewrite(
            id,
            Item(id, Universe.MUSIC, Kind.TRACK, "Autre", creators = listOf(Creator("Quelqu'un"))),
        )
        val back = items(listOf(id)).single()
        assertEquals("Autre", back.title)
        assertEquals(listOf("Quelqu'un"), back.creators.map { it.name })
        assertNull(back.durationMs)
        assertEquals(emptyList(), itemQueries.searchTitles("lumiere", 5).executeAsList())
    }

    @Test
    fun `order and duplicates are those asked for`() = test {
        val ids = (1..1_200).map { keep(found("n$it", "Song $it")) }
        val asked = ids.reversed() + ids.first() + ItemId("nothing")
        assertEquals(ids.reversed() + ids.first(), items(asked).map { it.id })
    }

    @Test
    fun `an ID depends on the plugin and on nothing else`() {
        assertEquals(itemId(Source("north", "t1")), itemId(Source("north", "t1")))
        assertNotEquals(itemId(Source("north", "t1")), itemId(Source("south", "t1")))
        assertNotEquals(itemId(Source("ab", "c")), itemId(Source("a", "bc")))
        // Written in the library of the user: it can never change.
        assertEquals("2e6b9146-1e54-8a88-b1ed-60ad03c88894", itemId(Source("north", "t1")).value)
    }

    @Test
    fun `folding keeps the letters of every script`() {
        assertEquals("ete a la mer", fold("  Été  à la MER "))
        assertEquals("انت عمري", fold("انت عمري"))
        assertEquals("fi 2", fold("ﬁ ２"))
        assertEquals("", fold(" "))
    }

    @Test
    fun `keep never resurrects a merged ID when its source was dropped`() = test {
        val old = Item(ItemId("old"), Universe.MUSIC, Kind.TRACK, "Lumière")
        val target = Item(ItemId("new"), Universe.MUSIC, Kind.TRACK, "Lumiere")
        keep(old)
        keep(target)
        onlineQueries.addSource("south", "s1", "old", "match")
        val stale = old.copy(source = Source("south", "s1"))

        assertEquals(true, merge(old.id, target.id))
        onlineQueries.forgetFound(target.id.value, "south")

        val kept = keep(stale)
        assertNotEquals(old.id, kept)
        assertEquals(target.id, known(old))
    }

    @Test
    fun `known agrees with keep after a source is removed from its item`() = test {
        val source = Source("north", "t1")
        val item = Item(itemId(source), Universe.MUSIC, Kind.TRACK, "Lumière", source = source)
        val first = keep(item)
        clearSources(first)

        assertNull(known(item))
    }

    @Test
    fun `keep follows a merged parent ID instead of dropping it`() = test {
        val oldAlbum = keep(Item(ItemId("a-old"), Universe.MUSIC, Kind.ALBUM, "Low Tide"))
        val newAlbum = keep(Item(ItemId("a-new"), Universe.MUSIC, Kind.ALBUM, "Low Tide"))
        assertEquals(true, merge(oldAlbum, newAlbum))

        val track =
            Item(
                ItemId("t1"),
                Universe.MUSIC,
                Kind.TRACK,
                "Harbour Lights",
                parent = Parent("Low Tide", id = oldAlbum),
            )
        val id = keep(track)
        assertEquals(newAlbum, items(listOf(id)).single().parent?.id)
    }

    @Test
    fun `the series of a volume can be opened`() = test {
        val series = Source("north", "s1")
        val volume = Source("north", "v3")
        val id =
            keep(
                Item(
                    itemId(volume),
                    Universe.BOOKS,
                    Kind.BOOK,
                    "Volume 3",
                    Section.MANGA,
                    parent = Parent("Rain Library", itemId(series), series),
                    number = 3,
                    source = volume,
                ),
            )
        assertEquals(itemId(series), items(listOf(id)).single().parent?.id)
    }

    @Test
    fun `keep fills missing creator person links on an existing item`() = test {
        val source = Source("north", "t1")
        val id = itemId(source)
        keep(
            Item(
                id,
                Universe.MUSIC,
                Kind.TRACK,
                "Lumière",
                creators = listOf(Creator("Ana")),
                source = source,
            ),
        )
        assertNull(items(listOf(id)).single().creators.single().person)

        val personSource = Source("north", "p1")
        keep(
            Item(
                id,
                Universe.MUSIC,
                Kind.TRACK,
                "Lumière",
                creators = listOf(Creator("Ana", itemId(personSource), personSource)),
                source = source,
            ),
        )
        assertEquals(itemId(personSource), items(listOf(id)).single().creators.single().person)
    }

    private fun found(
        id: String,
        title: String,
        creators: List<Creator> = emptyList(),
        durationMs: Long? = null,
        cover: Cover? = null,
        codes: Codes = Codes(),
        parent: Parent? = null,
        number: Int? = null,
        explicit: Boolean? = null,
    ): Item {
        val source = Source("north", id)
        return Item(
            itemId(source),
            Universe.MUSIC,
            Kind.TRACK,
            title,
            creators = creators,
            durationMs = durationMs,
            cover = cover,
            codes = codes,
            parent = parent,
            number = number,
            explicit = explicit,
            source = source,
        )
    }

    private fun test(block: Tables.() -> Unit) = runBlocking { database.use(block) }

    private fun Tables.clearSources(id: ItemId) = sourceQueries.clear(id.value)
}
