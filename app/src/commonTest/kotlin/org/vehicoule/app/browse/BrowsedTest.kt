package org.vehicoule.app.browse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Category
import org.vehicoule.api.Item
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Row
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.demo.DemoOnline

@OptIn(ExperimentalCoroutinesApi::class)
class BrowsedTest {
    private val items = DemoItems.albums

    /** Answers what it is given, one after the other. */
    private class Made(val pages: MutableList<Page>, val after: MutableList<Answer<Page>>) :
        Online by DemoOnline() {
        override fun page(place: Place): Flow<Page> = flowOf(pages.removeAt(0))

        override suspend fun morePage(next: Next) = after.removeAt(0)
    }

    private fun row(title: String, vararg items: Item) = Row(title, items.toList())

    @Test
    fun `a row that goes on is one row`() {
        val first = Page(listOf(row("A", items[0]), row("B", items[1])), next = Next("1"))
        val whole = first + Page(listOf(row("B", items[1], items[2]), row("C", items[3])))
        assertEquals(listOf("A", "B", "C"), whole.rows.map { it.title })
        assertEquals(listOf(items[1], items[2]), whole.rows[1].items)
        assertNull(whole.next)
    }

    @Test
    fun `two rows without a title are one when they hold the same kind`() {
        val tracks = DemoItems.tracks
        val first = Page(listOf(row("", tracks[0])), next = Next("1"))
        assertEquals(2, (first + Page(listOf(row("", items[0])))).rows.size)
        assertEquals(1, (first + Page(listOf(row("", tracks[1])))).rows.size)
    }

    @Test
    fun `a source that turns in circles is left`() = runTest {
        fun page(next: String) = Page(listOf(row("A", items[0])), next = Next(next))
        val online =
            Made(
                mutableListOf(page("1")),
                mutableListOf(Answer.Ok(page("2")), Answer.Ok(page("1"))),
            )
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        repeat(3) {
            browsed.more()
            runCurrent()
        }
        assertNull(browsed.next)
        assertEquals(emptyList(), online.after)
    }

    @Test
    fun `a page that does not come is only asked again on demand`() = runTest {
        val online =
            Made(
                mutableListOf(Page(listOf(row("A", items[0])), next = Next("1"))),
                mutableListOf(
                    Answer.Failed(Problem.OFFLINE),
                    Answer.Ok(Page(listOf(row("B", items[1])))),
                ),
            )
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        browsed.more()
        runCurrent()
        assertEquals(Problem.OFFLINE, browsed.stopped)
        browsed.more()
        runCurrent()
        assertEquals(1, browsed.page.rows.size)
        browsed.again()
        runCurrent()
        assertNull(browsed.stopped)
        assertEquals(2, browsed.page.rows.size)
    }

    @Test
    fun `a silent source can be asked again`() = runTest {
        val silent = PluginProblem("other", Problem.PLUGIN_FAILED)
        val online =
            Made(
                mutableListOf(
                    Page(listOf(row("A", items[0])), problems = listOf(silent)),
                    Page(listOf(row("A", items[0]), row("B", items[1]))),
                ),
                mutableListOf(),
            )
        val browsed = Browsed(online, Place.Explore(Universe.MUSIC), backgroundScope)
        runCurrent()
        assertTrue(browsed.page.problems.isNotEmpty())
        browsed.again()
        runCurrent()
        assertEquals(2, browsed.page.rows.size)
        assertTrue(browsed.page.problems.isEmpty())
        assertFalse(browsed.page.loading)
    }

    @Test
    fun `what a source gave stays when it does not answer again`() = runTest {
        val silent = PluginProblem("other", Problem.PLUGIN_FAILED)
        val online =
            Made(
                mutableListOf(
                    Page(listOf(row("A", items[0]), row("B", items[1])), problems = listOf(silent)),
                    Page(listOf(row("A", items[0])), problems = listOf(silent)),
                    Page(listOf(row("A", items[0]))),
                ),
                mutableListOf(),
            )
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        browsed.again()
        runCurrent()
        assertEquals(listOf("A", "B"), browsed.page.rows.map { it.title })
        assertEquals(listOf(silent), browsed.problems)
        // Once they all answered, the page is what they say.
        browsed.again()
        runCurrent()
        assertEquals(listOf("A"), browsed.page.rows.map { it.title })
    }

    @Test
    fun `one source comes back while another one goes`() = runTest {
        val silent = PluginProblem("other", Problem.PLUGIN_FAILED)
        val online =
            Made(
                mutableListOf(
                    Page(listOf(row("A", items[0]), row("B", items[1])), problems = listOf(silent)),
                    Page(listOf(row("A", items[2]), row("C", items[3])), problems = listOf(silent)),
                ),
                mutableListOf(),
            )
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        browsed.again()
        runCurrent()
        assertEquals(listOf("A", "B", "C"), browsed.page.rows.map { it.title })
        assertEquals(listOf(items[0], items[2]), browsed.page.rows[0].items)
    }

    @Test
    fun `two sources may have a row of the same name`() = runTest {
        val silent = PluginProblem("other", Problem.PLUGIN_FAILED)
        fun of(source: String, item: Item) =
            Row("Top", listOf(item), Place.Inside(Universe.MUSIC, "Top", Source(source, "1")))
        val one = of("one", items[0])
        val two = of("two", items[1])
        val online =
            Made(
                mutableListOf(
                    Page(listOf(two), problems = listOf(silent)),
                    Page(listOf(one, two), problems = listOf(silent)),
                ),
                mutableListOf(),
            )
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        browsed.again()
        runCurrent()
        assertEquals(listOf(two, one), browsed.page.rows)
    }

    @Test
    fun `categories stay while the sources are asked again`() = runTest {
        val silent = PluginProblem("other", Problem.PLUGIN_FAILED)
        val place = Place.Inside(Universe.MUSIC, "Jazz", Source("a plugin", "1"))
        val whole = Page(categories = listOf(Category(place)), problems = listOf(silent))
        val answers = MutableSharedFlow<Page>()
        val online =
            object : Online by DemoOnline() {
                override fun page(place: Place) = answers
            }
        val browsed = Browsed(online, Place.Explore(Universe.MUSIC), backgroundScope)
        runCurrent()
        answers.emit(whole)
        runCurrent()
        browsed.again()
        runCurrent()
        answers.emit(Page(loading = true))
        runCurrent()
        assertEquals(whole.categories, browsed.page.categories)
        // Another source comes first: it is added, and nothing goes away.
        val other = Category(place.copy(source = Source("other", "1")))
        answers.emit(Page(categories = listOf(other), loading = true))
        runCurrent()
        assertEquals(whole.categories + other, browsed.page.categories)
        answers.emit(Page(categories = whole.categories + other, loading = true))
        runCurrent()
        assertEquals(2, browsed.page.categories.size)
    }

    @Test
    fun `rows without a title stay too while the sources are asked again`() = runTest {
        val answers = MutableSharedFlow<Page>()
        val online =
            object : Online by DemoOnline() {
                override fun page(place: Place) = answers
            }
        val browsed = Browsed(online, Place.Home(Universe.MUSIC), backgroundScope)
        runCurrent()
        answers.emit(Page(listOf(row("", items[0]), row("", DemoItems.tracks[0]))))
        browsed.again()
        runCurrent()
        answers.emit(Page(listOf(row("", items[1])), loading = true))
        runCurrent()
        assertEquals(2, browsed.page.rows.size)
    }

    @Test
    fun `a page that no source gave is not an empty one`() = runTest {
        val silent = PluginProblem("other", Problem.OFFLINE)
        val online =
            Made(
                mutableListOf(Page(problems = listOf(silent)), Page(listOf(row("A")))),
                mutableListOf(),
            )
        val browsed = Browsed(online, Place.Explore(Universe.MUSIC), backgroundScope)
        runCurrent()
        assertFalse(browsed.nothingThere)
        browsed.again()
        runCurrent()
        assertTrue(browsed.nothingThere)
    }

    @Test
    fun `a page is found again from its text`() {
        val place = Place.Inside(Universe.MUSIC, "Rock\nand roll", Source("a plugin", "id 1"))
        assertEquals(place, insideOf(pageOf(place)))
        assertNull(insideOf("${INSIDE}written otherwise"))
        assertNull(insideOf("item 3"))
    }
}
