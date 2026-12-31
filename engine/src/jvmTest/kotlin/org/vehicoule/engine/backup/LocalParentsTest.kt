package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Tags
import org.vehicoule.engine.itemId
import org.vehicoule.engine.library.album
import org.vehicoule.engine.library.await
import org.vehicoule.engine.library.book
import org.vehicoule.engine.library.person
import org.vehicoule.engine.makeList
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent

/** Local albums and artists take back their likes and follows after a restore. */
class LocalParentsTest {
    private val phone = Phone()
    private val other = Phone()
    private val northAlb = alb("a1", "Été", "Émile")
    private val northArt = art("p1", "Émile")

    @AfterTest fun clean() = listOf(phone, other).forEach(Phone::close)

    private fun onPhone(f: suspend LocalEngine.() -> Unit) = runBlocking { phone.run { f() } }

    private fun alb(id: String, t: String, by: String? = null, p: String = "north") =
        Source(p, id).let {
            album(itemId(it).value, t, listOfNotNull(by?.let(::Creator)), source = it)
        }

    private fun art(id: String, name: String, p: String = "north") =
        Source(p, id).let { person(itemId(it).value, name, source = it) }

    private fun song(t: String, by: String = "Émile", a: String = "Été", aBy: String? = by) =
        Tags(t, by, a, aBy, durationMs = 200_000)

    private suspend fun backupOf(
        listed: Boolean = false,
        items: suspend LocalEngine.() -> List<Item>,
    ): ByteArray {
        lateinit var bytes: ByteArray
        other.run {
            val picked = items()
            picked.forEach { library.like(it, true) }
            if (listed) library.makeList(Universe.MUSIC, "Fav", picked)
            bytes = settings.backup()
        }
        return bytes
    }

    private suspend fun LocalEngine.restore(bytes: ByteArray) =
        assertEquals(Answer.Ok(Unit), settings.restore(bytes))

    private suspend fun LocalEngine.liked(kind: Kind? = null, u: Universe = Universe.MUSIC) =
        library.shelf(Shelf.LIKED, u, setOfNotNull(kind)).first().map { it.id }

    private suspend fun LocalEngine.likedParents() = liked(Kind.ALBUM) to liked(Kind.PERSON)

    private suspend fun LocalEngine.albums() =
        library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first()

    private suspend fun LocalEngine.parent() =
        albums().single().let { it to checkNotNull(it.creators.single().person) }

    private suspend fun LocalEngine.scan(vararg files: Pair<String, Tags>, on: Phone = phone) {
        val n = on.folders.tagCalls.get()
        files.forEachIndexed { i, (p, t) -> on.folders.put("/m", p, t, bytes = 1_000L + n + i) }
        library.addFolder("/m", "Music")
    }

    private suspend fun LocalEngine.assertTookBack(alb: Item, art: ItemId, ids: Set<ItemId>) {
        assertEquals(listOf(alb.id) to listOf(art), likedParents())
        library.marks.await { alb.id in it.liked && art in it.liked }
        val a = library.details(alb).first().content.items.map { it.id }.toSet()
        val p = library.details(person(art.value, "")).first().content.items.map { it.id }.toSet()
        assertEquals(ids to ids, a to p)
        val list = library.lists(Universe.MUSIC).first().single()
        assertEquals(listOf(alb.id, art), library.entries(list.id).first().map { it.item.id })
        val r = phone.rows("SELECT id FROM item WHERE sort_title IN ('ete','emile') ORDER BY kind")
        val w = phone.rows("SELECT id FROM restored JOIN item ON id=item_id WHERE kind!='track'")
        assertEquals(listOf(alb.id.value, art.value) to emptyList<String>(), r to w)
    }

    @Test
    fun `already scanned album and artist take back likes and list places`() = onPhone {
        scan("a/1.mp3" to song("Dawn", "EMILE", "ETE"), "a/2.mp3" to song("Dusk", "EMILE", "ETE"))
        val (alb, art) = parent()
        val ids = tracks().map { it.id }.toSet().also { assertEquals(2, it.size) }
        restore(backupOf(true) { listOf(northAlb, northArt) })
        assertTookBack(alb, art, ids)
    }

    @Test
    fun `files scanned after restore and restart take back likes`() = runBlocking {
        val bytes = backupOf(true) { listOf(northAlb, northArt) }
        phone.run { restore(bytes) }
        phone.run {
            assertEquals(listOf(northAlb.id) to listOf(northArt.id), likedParents())
            scan("o/1.mp3" to Tags("Harbour Lights", "Olof", durationMs = 180_000))
            assertEquals(listOf(northAlb.id), liked(Kind.ALBUM))
            // Without albumArtist, the album still takes its artist from its tracks.
            scan("e/1.mp3" to song("Dawn", "emile", "ETE", null))
            val (alb, art) = parent()
            val ids = tracks().filter { it.parent?.id == alb.id }.map { it.id }.toSet()
            assertTookBack(alb, art, ids)
        }
    }

    @Test
    fun `backup from local files joins on another device`() = onPhone {
        scan("a/2.mp3" to song("Dusk", "EMILE", "ETE"))
        val (alb, art) = parent()
        restore(
            backupOf(true) {
                scan("1.mp3" to song("Dawn"), on = other)
                parent().let { (a, p) -> listOf(a, person(p.value, "Émile")) }
            },
        )
        val ids = tracks().map { it.id }.toSet().also { assertEquals(2, it.size) }
        assertTookBack(alb, art, ids)
    }

    @Test
    fun `restoring the same backup twice after joining adds nothing more`() = runBlocking {
        val bytes = backupOf(true) { listOf(northAlb, northArt) }
        phone.run {
            scan("a/1.mp3" to song("Dawn", "EMILE", "ETE"))
            val (alb, art) = parent()
            restore(bytes)
            assertEquals(listOf(alb.id) to listOf(art), likedParents())
            val once = phone.dump()
            restore(bytes)
            assertSameContent(once, phone.dump(), "the second time")
        }
        val once = phone.dump()
        phone.run { restore(bytes) }
        assertSameContent(once, phone.dump(), "after a restart")
    }

    @Test
    fun `only present local files count`() = onPhone {
        scan("a/1.mp3" to song("Dawn"))
        val (alb, art) = parent()
        phone.folders.remove("/m", "a/1.mp3")
        library.scan()
        assertEquals(0, parent().first.count)
        restore(backupOf { listOf(northAlb, northArt) })
        assertEquals(listOf(northAlb.id) to listOf(northArt.id), likedParents())
        scan("a/1.mp3" to song("Dawn"))
        assertEquals(listOf(alb.id) to listOf(art), likedParents())
    }

    @Test
    fun `looser names, other artists and unknown artists do not join`() = onPhone {
        val albs = listOf(alb("a2", "Été (Deluxe)", "Émile"), alb("a3", "Été", "Olof"))
        val unk = listOf(alb("a4", "Été"), alb("a5", "Mix", "Ana"), alb("a6", "Mix", p = "south"))
        val otherArt = art("p2", "Émile Trio")
        scan("a/1.mp3" to song("Dawn"), "m/1.mp3" to song("M1", "Ana", "Mix", null))
        scan("m/2.mp3" to song("M2", "Olof", "Mix", null))
        assertEquals(emptyList(), albums().single { it.title == "Mix" }.creators)
        restore(backupOf { albs + unk + otherArt })
        assertEquals((albs + unk).map { it.id }.toSet(), liked(Kind.ALBUM).toSet())
        assertEquals(listOf(otherArt.id), liked(Kind.PERSON))
    }

    @Test
    fun `ambiguous local or restored parents join none and keep all likes`() = onPhone {
        val albs = listOf(northAlb, alb("a2", "Low", "Ana"), alb("77", "LOW", "ana", "south"))
        val arts = listOf(art("p2", "Ana"), art("78", "ANA", "south"))
        scan("d1/1.mp3" to song("T1", aBy = null), "d2/2.mp3" to song("T2", aBy = null))
        scan("a/1.mp3" to song("T3", "Ana", "Low"))
        assertEquals(2, albums().count { it.title == "Été" && it.creators.size == 1 })
        restore(backupOf { albs + arts })
        library.scan()
        assertEquals(albs.map { it.id }.toSet(), liked(Kind.ALBUM).toSet())
        assertEquals(arts.map { it.id }.toSet(), liked(Kind.PERSON).toSet())
        assertEquals(emptyList(), phone.rows("SELECT id FROM merged"))
    }

    @Test
    fun `another universe never matches a local album or artist`() = onPhone {
        val b = book("b1", "Été", listOf(Creator("Émile")))
        val a = person("a1", "Émile", universe = Universe.BOOKS)
        scan("a/1.mp3" to song("Dawn"))
        restore(backupOf { listOf(b, a) })
        assertEquals(emptyList<ItemId>() to emptyList(), likedParents())
        assertEquals(setOf(b.id, a.id), liked(u = Universe.BOOKS).toSet())
    }

    @Test
    fun `an unknown second artist cannot turn a duet into a solo album`() = onPhone {
        scan("a/1.mp3" to song("Dawn"))
        val duet = northAlb.copy(creators = northAlb.creators + Creator(" "))
        restore(backupOf { listOf(duet) })
        assertEquals(listOf(duet.id), liked(Kind.ALBUM))
    }

    @Test
    fun `a restored like never moves to an artist with another name`() = onPhone {
        val otherArtist = art("p-ba", "バル")
        val bytes = backupOf { listOf(otherArtist) }
        scan("1.mp3" to Tags("A", "ハル", durationMs = 100_000))
        restore(bytes)
        val liked = library.shelf(Shelf.LIKED, Universe.MUSIC, setOf(Kind.PERSON)).first()
        assertEquals(listOf("バル"), liked.map { it.title })
    }
}
