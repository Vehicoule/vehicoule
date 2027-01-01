package org.vehicoule.engine.downloads

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

/** Playing and downloading a group read it the same way. */
class ContentsTest {
    private fun item(id: String, kind: Kind = Kind.EPISODE) =
        Item(ItemId(id), Universe.VIDEO, kind, id)

    private val details = HashMap<String, Details>()
    private val more = HashMap<String, Answer<ItemList>>()

    private inline fun <reified T> only(crossinline answer: (Any?) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, _, given ->
            answer(given[0])
        } as T

    private val library =
        only<Library> { asked ->
            val item = asked as Item
            flowOf(Details(item, loading = true), details[item.id.value] ?: Details(item))
        }
    // A value class is its value there.
    private val online = only<Online> { next -> more.getValue(next as String) }

    private fun holds(
        group: String,
        items: List<Item>,
        next: String? = null,
        fails: Problem? = null,
    ) {
        val list = ItemList(items, next?.let(::Next))
        details[group] = Details(item(group), content = list, problem = fails)
    }

    private fun read(group: Item): Pair<List<List<String>>, Problem?> = runBlocking {
        val pages = mutableListOf<List<String>>()
        val problem =
            readContents(group, online, library::details) { page ->
                pages += page.map { it.id.value }
            }
        pages to problem
    }

    @Test
    fun `a series gives its seasons in order, page after page`() {
        val seasons = listOf(item("s1", Kind.SEASON), item("special"), item("s2", Kind.SEASON))
        holds("series", seasons)
        holds("s1", listOf(item("1"), item("2")), next = "s1+")
        more["s1+"] = Answer.Ok(ItemList(listOf(item("2"), item("3"))))
        holds("s2", listOf(item("4")))
        val pages = listOf(listOf("1", "2"), listOf("3"), listOf("special"), listOf("4"))
        assertEquals(pages to null, read(item("series", Kind.SERIES)))
    }

    @Test
    fun `an episode of a season is not given again by its series`() {
        holds("series", listOf(item("s1", Kind.SEASON)), next = "series+")
        holds("s1", listOf(item("1")))
        more["series+"] = Answer.Ok(ItemList(listOf(item("1"), item("2"))))
        assertEquals(listOf(listOf("1"), listOf("2")) to null, read(item("series", Kind.SERIES)))
    }

    @Test
    fun `a playlist may hold the same song twice, and gives only what plays`() {
        val songs = listOf(item("1"), item("person", Kind.PERSON), item("2"), item("1"))
        holds("list", songs, next = "list+")
        more["list+"] = Answer.Ok(ItemList(listOf(item("2"))))
        val pages = listOf(listOf("1", "2", "1"), listOf("2"))
        assertEquals(pages to null, read(item("list", Kind.PLAYLIST)))
    }

    @Test
    fun `a page that fails comes after those before it`() {
        holds("album", listOf(item("1")), next = "album+")
        more["album+"] = Answer.Failed(Problem.OFFLINE)
        val album = item("album", Kind.PLAYLIST)
        assertEquals(listOf(listOf("1")) to Problem.OFFLINE, read(album))
        assertEquals(
            Answer.Failed(Problem.OFFLINE),
            runBlocking { contents(album, online, library::details) },
        )
    }

    @Test
    fun `what the device knows is given even when no plugin answers`() {
        holds("album", listOf(item("1")), fails = Problem.OFFLINE)
        assertEquals(listOf(listOf("1")) to Problem.OFFLINE, read(item("album", Kind.PLAYLIST)))
    }

    @Test
    fun `a person gives their songs, not their albums`() {
        holds("person", listOf(item("1"), item("album", Kind.PLAYLIST), item("2")))
        holds("album", listOf(item("3")))
        assertEquals(listOf(listOf("1", "2")) to null, read(item("person", Kind.PERSON)))
    }
}
