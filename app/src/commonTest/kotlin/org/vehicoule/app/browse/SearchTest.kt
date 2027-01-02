package org.vehicoule.app.browse

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.demo.DemoOnline

@OptIn(ExperimentalCoroutinesApi::class)
class SearchTest {
    private val albums = DemoItems.albums
    private val tracks = DemoItems.tracks

    /** The longer the words, the sooner they are found. */
    private inner class Shelves : Library by DemoEngine().library {
        override suspend fun search(
            text: String,
            universe: Universe,
            kinds: Set<Kind>,
            limit: Int,
        ): List<Item> {
            // A query that has started does not stop at once.
            withContext(NonCancellable) { delay(stubborn) }
            delay(100L / text.length)
            return listOf(albums[text.length])
        }

        override suspend fun searchLists(text: String, universe: Universe) =
            listOf(UserList(ItemId("mine"), universe, "$named $text", 3, emptyList()))

        var named = "My"
    }

    private inner class Sources : Online by DemoOnline() {
        val asked = mutableListOf<String>()
        var problems = emptyList<PluginProblem>()
        var found = listOf(albums[0], tracks[0])
        var after: Answer<ItemList> = Answer.Failed(Problem.OFFLINE)

        override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> =
            flow {
                asked += text + kinds.joinToString("") { " $it" }
                delay(50)
                val items = if (kinds.isEmpty()) found else tracks.take(3)
                emit(Found(ItemList(items, Next("1")), problems = problems))
            }

        override suspend fun more(next: Next) = after
    }

    private val sources = Sources()
    private var stubborn = 0L

    private val library = Shelves()

    private fun TestScope.search(words: String = "", asked: String? = null): Search {
        val search = Search(library, sources, Universe.MUSIC, backgroundScope, words, asked)
        backgroundScope.launch { search.follow() }
        runCurrent()
        return search
    }

    private fun TestScope.type(search: Search, words: String) {
        search.field.setTextAndPlaceCursorAtEnd(words)
        Snapshot.sendApplyNotifications()
        runCurrent()
    }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `typing asks the library and no source`() = runTest {
        val search = search()
        type(search, "a")
        type(search, "ab")
        after(200)
        // What was found for the first letter came too late.
        assertEquals(listOf(albums[2]), search.yours)
        assertTrue(search.upToDate)
        assertEquals(emptyList(), sources.asked)
    }

    @Test
    fun `the playlists of the user are found too`() = runTest {
        val search = search()
        type(search, "ab")
        after(200)
        assertEquals(listOf("My ab"), search.lists.map { it.title })
        search.submit()
        search.choose(Kind.ALBUM)
        assertEquals(emptyList(), search.lists)
        search.choose(Kind.PLAYLIST)
        assertEquals(1, search.lists.size)
        type(search, "")
        after(200)
        assertEquals(emptyList(), search.lists)
    }

    @Test
    fun `what changes in the library is read again, and the sources are left alone`() = runTest {
        val search = search()
        type(search, "ab")
        search.submit()
        after(200)
        library.named = "Our"
        search.lookAgain()
        Snapshot.sendApplyNotifications()
        after(200)
        assertEquals(listOf("Our ab"), search.lists.map { it.title })
        assertEquals(listOf("ab"), sources.asked)
    }

    @Test
    fun `other words forget what the sources said`() = runTest {
        val search = search()
        search.submit()
        assertNull(search.asked)
        type(search, " swing ")
        search.submit()
        search.submit()
        after(60)
        assertEquals(listOf("swing"), sources.asked)
        assertEquals(listOf(albums[0], tracks[0]), search.theirs)
        type(search, "swing ")
        assertEquals("swing", search.asked)
        type(search, "swin")
        assertNull(search.asked)
        assertEquals(emptyList(), search.theirs)
    }

    @Test
    fun `a late source does not answer other words`() = runTest {
        val search = search()
        type(search, "swing")
        search.submit()
        type(search, "jazz")
        after(200)
        assertEquals(emptyList(), search.theirs)
        assertFalse(search.loading)
    }

    @Test
    fun `Enter is not lost while the library still looks for older words`() = runTest {
        stubborn = 20
        val search = search()
        type(search, "x")
        type(search, "xa")
        search.field.setTextAndPlaceCursorAtEnd("xab")
        search.submit()
        // The library is done with the first letter before the last one is known to have changed.
        after(30)
        Snapshot.sendApplyNotifications()
        after(200)
        assertEquals("xab", search.asked)
        assertEquals(listOf(albums[0], tracks[0]), search.theirs)
    }

    @Test
    fun `one kind is shown at once then asked for`() = runTest {
        val search = search()
        type(search, "swing")
        search.submit()
        after(60)
        search.choose(Kind.TRACK)
        assertEquals(listOf(tracks[0]), search.theirs)
        after(60)
        assertEquals(tracks.take(3), search.theirs)
        search.choose(null)
        search.choose(Kind.TRACK)
        assertEquals(listOf("swing", "swing TRACK"), sources.asked)
    }

    @Test
    fun `all of one kind stays that kind until other words are written`() = runTest {
        val search =
            Search(library, sources, Universe.MUSIC, backgroundScope, "one", only = Kind.TRACK)
        backgroundScope.launch { search.follow() }
        after(200)
        // The library only has an album for these words.
        assertEquals(emptyList(), search.yours)
        assertEquals(emptyList(), search.lists)
        type(search, "four")
        after(200)
        assertEquals(listOf(albums[4]), search.yours)
        // Nothing on the page says that there was a kind: the first words do not bring it back.
        type(search, "one")
        assertNull(search.kind)
    }

    @Test
    fun `one source comes back while another one goes`() = runTest {
        sources.problems = listOf(PluginProblem("other", Problem.PLUGIN_FAILED))
        val search = search()
        type(search, "swing")
        search.submit()
        after(60)
        sources.found = listOf(tracks[1])
        search.again()
        after(60)
        assertEquals(listOf(albums[0], tracks[0], tracks[1]), search.theirs)
        assertEquals(1, search.problems.size)
    }

    @Test
    fun `what was found of a kind stays when its source does not answer for it`() = runTest {
        sources.problems = listOf(PluginProblem("other", Problem.PLUGIN_FAILED))
        sources.found = listOf(albums[0], tracks[5])
        val search = search()
        type(search, "swing")
        search.submit()
        after(60)
        search.choose(Kind.TRACK)
        after(60)
        assertEquals(listOf(tracks[5]) + tracks.take(3), search.theirs)
    }

    @Test
    fun `what follows is asked again on demand`() = runTest {
        val search = search()
        type(search, "swing")
        search.submit()
        after(60)
        search.more()
        runCurrent()
        assertEquals(Problem.OFFLINE, search.stopped)
        assertEquals(2, search.theirs.size)
        sources.after = Answer.Ok(ItemList(listOf(tracks[0], tracks[1])))
        search.again()
        runCurrent()
        assertNull(search.stopped)
        assertEquals(listOf(albums[0], tracks[0], tracks[1]), search.theirs)
        assertNull(search.next)
    }

    @Test
    fun `a silent source is asked again and what came stays`() = runTest {
        sources.problems = listOf(PluginProblem("other", Problem.PLUGIN_FAILED))
        val search = search()
        type(search, "swing")
        search.submit()
        after(60)
        assertEquals(1, search.problems.size)
        sources.problems = emptyList()
        search.again()
        assertEquals(2, search.theirs.size)
        after(60)
        assertTrue(search.problems.isEmpty())
    }

    @Test
    fun `a search comes back after Android stopped the app`() = runTest {
        val searches = Searches()
        val _ = searches.of("search 1") { _, _ -> search("swing", "swing") }
        val _ = searches.of("search 2") { _, _ -> search("jazz") }
        val back = Searches(searches.saved())
        val one = back.of("search 1") { words, asked -> search(words, asked) }
        after(60)
        assertEquals("swing", one.asked)
        assertEquals(2, one.theirs.size)
        val two = back.of("search 2") { words, asked -> search(words, asked) }
        assertEquals("jazz", two.words)
        assertNull(two.asked)
    }

    @Test
    fun `a search whose page was not seen again is kept all the same`() = runTest {
        val searches = Searches()
        val _ = searches.of("search 1") { _, _ -> search("swing", "swing") }
        val _ = searches.of("search 2") { _, _ -> search("jazz") }
        val once = Searches(searches.saved())
        val _ = once.of("search 2") { words, asked -> search(words, asked) }
        val twice = Searches(once.saved())
        val one = twice.of("search 1") { words, asked -> search(words, asked) }
        assertEquals("swing", one.words)
        assertEquals("swing", one.asked)
    }

    @Test
    fun `a forgotten search asks no more`() = runTest {
        val searches = Searches()
        val first = searches.of("search 0") { _, _ -> search("swing").also { it.submit() } }
        for (i in 1..16) {
            val _ = searches.of("search $i") { _, _ -> search() }
        }
        after(200)
        assertEquals(emptyList(), first.theirs)
        // Its page starts again from nothing, not from what it was long ago.
        assertEquals("", searches.of("search 0") { words, _ -> search(words) }.words)
    }

    @Test
    fun `the search that is read is never the one forgotten`() = runTest {
        val searches = Searches()
        val first = searches.of("search 0") { _, _ -> search("swing") }
        for (i in 1..40) {
            val _ = searches.of("search $i") { _, _ -> search() }
            assertEquals(first, searches.of("search 0") { _, _ -> search() })
        }
        assertTrue(searches.saved().size < 40 * 3)
    }
}
