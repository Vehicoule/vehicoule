package org.vehicoule.app.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.vehicoule.api.Item
import org.vehicoule.api.Universe
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.lists.ALL
import org.vehicoule.app.settings.MORE_PLUGINS
import org.vehicoule.app.settings.SETTINGS
import org.vehicoule.app.settings.SOURCES

class PlacesTest {
    private val places = Places()

    private fun open() = places.pages.map { it.page }

    @Test
    fun eachTabOfEachUniverseKeepsItsPages() {
        places.choose(Tab.LIBRARY)
        places.open("album")
        places.open("artist")
        places.choose(Universe.VIDEO)
        // The bar did not move, and this library has its own pages.
        assertEquals(Tab.LIBRARY, places.tab)
        assertEquals(emptyList(), open())
        places.open("film")
        places.choose(Tab.EXPLORE)
        assertEquals(emptyList(), open())
        places.choose(Universe.MUSIC)
        places.choose(Tab.LIBRARY)
        assertEquals(listOf("album", "artist"), open())
        assertEquals(3, places.all.size)
    }

    @Test
    fun theCurrentTabTouchedAgainGoesBackToItsStart() {
        places.open("album")
        places.open("artist")
        places.choose(Tab.HOME)
        assertEquals(emptyList(), open())
        assertEquals(0, places.toTop)
        places.choose(Tab.HOME)
        assertEquals(1, places.toTop)
        places.choose(Universe.MUSIC)
        assertEquals(2, places.toTop)
    }

    @Test
    fun everyMoveIsSeenEvenTowardsThePageAlreadyThere() {
        places.open("album")
        val before = places.moves
        places.open("album")
        assertEquals(listOf("album"), open())
        assertEquals(before + 1, places.moves)
    }

    @Test
    fun backClosesThePageThenGoesHomeThenLeaves() {
        places.choose(Tab.EXPLORE)
        places.open("album")
        assertTrue(places.back())
        assertEquals(Tab.EXPLORE, places.tab)
        assertTrue(places.back())
        assertEquals(Tab.HOME, places.tab)
        assertFalse(places.back())
    }

    @Test
    fun forwardOpensAgainWhatBackClosedUntilAnotherPageIsOpened() {
        places.open("album")
        places.open("artist")
        places.back()
        places.back()
        assertTrue(places.canGoForward)
        places.forward()
        assertEquals(listOf("album"), open())
        places.choose(Tab.EXPLORE)
        assertFalse(places.canGoForward)
        places.choose(Tab.HOME)
        places.open("list")
        assertFalse(places.canGoForward)
    }

    @Test
    fun aPageThatIsAlreadyShownIsNotOpenedTwice() {
        places.open("settings")
        places.open("settings")
        assertEquals(listOf("settings"), open())
        places.open("album")
        places.open("settings")
        // The same page further on is another one, with its own scroll position.
        assertEquals(3, places.pages.toSet().size)
    }

    @Test
    fun searchOpensOnceThenGoesBackToItsField() {
        places.seek()
        val first = open()
        assertTrue(places.seeking)
        val before = places.moves
        places.seek()
        assertEquals(first, open())
        // What lies over it goes away.
        assertEquals(before + 1, places.moves)
        assertEquals(2, places.seeks)
        places.open("album")
        places.seek()
        // With its own words: the one before keeps what it found.
        assertEquals(3, open().toSet().size)
    }

    @Test
    fun everythingComesBackAfterAndroidStoppedTheApp() {
        places.choose(Universe.VIDEO)
        places.choose(Tab.LIBRARY)
        places.section = 2
        places.open("search a b")
        places.choose(Universe.MUSIC)
        val saved = places.saved { it.title }
        val back = Places(saved)
        assertEquals(saved, back.saved { it.title })
        assertEquals(Tab.LIBRARY, back.tab)
        assertEquals(0, back.section)
        back.choose(Universe.VIDEO)
        assertEquals(2, back.section)
        assertEquals(listOf("search a b"), back.pages.map { it.page })
    }

    @Test
    fun thePageOfAnItemComesBackWithIt() {
        val (album, other) = DemoItems.albums
        places.open("first")
        places.open(album)
        places.open("$ALL${other.id.value}", other)
        fun textOf(item: Item) = "text of ${item.id.value}"
        val saved = places.saved(::textOf)
        val back = Places(saved) { text -> listOf(album, other).find { textOf(it) == text } }
        assertEquals(places.pages, back.pages)
        assertEquals(listOf(null, album, other), back.pages.map { it.item })
        // Written by another version: that page alone is missing.
        val less = Places(saved) { text -> other.takeIf { textOf(it) == text } }
        assertEquals(listOf(null, other), less.pages.map { it.item })
    }

    @Test
    fun aPageKnowsItsItemOnceTheSourcesAnswered() {
        val whole = DemoItems.albums.first()
        val named = whole.copy(cover = null, creators = emptyList())
        places.open(named)
        places.know("${places.pages.last()}", whole)
        assertEquals(whole, places.pages.last().item)
        // The same page: nothing opens, and it keeps its place.
        assertEquals(1, places.pages.size)
        places.know("${places.pages.last()}", DemoItems.albums.last())
        assertEquals(whole, places.pages.last().item)
    }

    @Test
    fun thePageOfAnItemWithoutItIsNotOpened() {
        places.open("first")
        places.open("item lost")
        places.open("${ALL}lost")
        assertEquals(listOf("first"), Places(places.saved { "" }).pages.map { it.page })
    }

    @Test
    fun whatAnotherVersionSavedIsForgotten() {
        for (odd in listOf("SPACE HOME", "MUSIC", "", "MUSIC HOME|VIDEO 9|MUSIC HOME x", LINES)) {
            val back = Places(odd.split("|"))
            assertEquals(Tab.HOME, back.tab)
            assertEquals(emptyList(), back.pages)
        }
    }

    private companion object {
        /** All of it can be read but the last line, which has no page. */
        const val LINES = "MUSIC HOME|MUSIC 0|VIDEO 0|BOOKS 0|MUSIC HOME 0"
    }

    @Test
    fun settingsAreOpenedOnceAndFoundAgainFromTheirPages() {
        val places = Places()
        places.settings()
        places.open(SOURCES)
        places.open(MORE_PLUGINS)
        places.settings()
        assertEquals(listOf(SETTINGS), places.pages.map { it.page })
    }
}
