package org.vehicoule.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.vehicoule.api.Item
import org.vehicoule.api.Library
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.ALL
import org.vehicoule.app.lists.ITEM
import org.vehicoule.app.lists.hasImage
import org.vehicoule.app.lists.pageOf
import org.vehicoule.app.settings.SETTINGS

enum class Tab {
    HOME,
    EXPLORE,
    LIBRARY,
}

/**
 * A [page] opened over a tab, at its [depth]: the same page twice is two of them. Its text is the
 * key under which its scroll position is kept. [item] is what it shows, when it is the page of one.
 */
internal data class Opened(
    val universe: Universe,
    val tab: Tab,
    val depth: Int,
    val page: String,
    val item: Item? = null,
) {
    override fun toString() = "$universe $tab $depth $page"
}

/**
 * Where the user is. Each tab of each universe keeps the pages opened over it. Changing universe
 * stays on the same tab, so that the bar does not move.
 */
@Stable
class Places
internal constructor(saved: List<String> = emptyList(), itemFrom: (String) -> Item? = { null }) {
    var universe by mutableStateOf(Universe.MUSIC)
        private set

    var tab by mutableStateOf(Tab.HOME)
        private set

    /** Of every tab, in the order they were opened. */
    internal val all = mutableStateListOf<Opened>()
    private val closed = mutableStateListOf<Opened>()
    private val sections = mutableStateMapOf<Universe, Int>()

    /** Counts how often the current tab was touched again: the page then goes back to its top. */
    internal var toTop by mutableIntStateOf(0)
        private set

    /** The last move opened or closed a page, which slides. Anything else only appears. */
    internal var slides = false
        private set

    /** Counts every move, also towards the page already there: what lies over it goes away. */
    internal var moves by mutableIntStateOf(0)
        private set

    /** Closes what lies over the pages, lyrics or player: back concerns it first. */
    internal var over: (() -> Unit)? = null

    private fun move(slides: Boolean) {
        this.slides = slides
        moves++
    }

    /** Counts how often search was asked for: its field is then ready to type. */
    internal var seeks by mutableIntStateOf(0)
        private set

    /** Until the field has heard it. */
    internal var seeking = false

    private val images = mutableStateMapOf<String, Boolean>()

    /** The open page shows a large image under the controls. */
    internal val overImage
        get() =
            pages.lastOrNull().let {
                if (it == null) images[tabKey] == true else images["$it"] ?: hasImage(it.page)
            }

    /** Of the tab itself, for its image and its scroll position. */
    internal val tabKey
        get() = "$universe $tab"

    /** [key] is the text of its [Opened], or the [tabKey] of a tab. */
    internal fun showImage(key: String, there: Boolean) {
        images[key] = there
    }

    /** What it showed is gone: it cannot be opened again, neither back nor forward. */
    internal fun forget(page: String) {
        move(slides = pages.lastOrNull()?.page == page)
        all.filter { it.page == page }.forEach { images -= "$it" }
        all.removeAll { it.page == page }
        closed.removeAll { it.page == page }
    }

    /** Films, comics... Zero is everything. */
    internal var section
        get() = sections[universe] ?: 0
        set(value) {
            sections[universe] = value
        }

    internal val pages
        get() = all.filter(::here)

    internal val canGoForward
        get() = closed.any(::here)

    init {
        restore(saved, itemFrom)
    }

    fun choose(universe: Universe) {
        if (universe == this.universe) return again()
        move(slides = false)
        this.universe = universe
    }

    internal fun choose(tab: Tab) {
        if (tab == this.tab) return again()
        move(slides = false)
        this.tab = tab
    }

    private fun again() {
        move(slides = true)
        pages.forEach { images -= "$it" }
        if (!all.removeAll(::here)) toTop++
        closed.removeAll(::here)
    }

    internal fun open(item: Item) = open(pageOf(item), item)

    internal fun open(page: String, item: Item? = null) {
        val pages = pages
        move(slides = true)
        if (pages.lastOrNull()?.page == page) return
        // Not their number: one in the middle may have been forgotten.
        all += Opened(universe, tab, (pages.lastOrNull()?.depth ?: -1) + 1, page, item)
        closed.removeAll(::here)
    }

    /** What the sources said of an item opened by its name alone: pinned, it has its cover. */
    internal fun know(page: String, item: Item) {
        val at = all.indexOfLast { "$it" == page }
        if (at >= 0 && all[at].item?.id == item.id) all[at] = all[at].copy(item = item)
    }

    /** Opens the settings, or goes back to them from one of their pages. */
    internal fun settings() {
        while (pages.any { it.page == SETTINGS } && pages.last().page.startsWith("$SETTINGS ")) {
            close()
        }
        open(SETTINGS)
    }

    /** Opens a search, or goes back to the field of the one that is open. */
    internal fun seek() {
        seeking = true
        seeks++
        val there = pages.lastOrNull()?.page?.takeIf { it.startsWith(SEARCH) }
        open(there ?: newSearch())
    }

    /** False when there is nothing left to go back to: the system then leaves the app. */
    internal fun back(): Boolean {
        if (close()) return true
        if (tab == Tab.HOME) return false
        choose(Tab.HOME)
        return true
    }

    fun close(): Boolean {
        val last = pages.lastOrNull() ?: return false
        move(slides = true)
        all -= last
        images -= "$last"
        closed += last
        return true
    }

    fun forward() {
        val next = closed.lastOrNull(::here) ?: return
        move(slides = true)
        closed -= next
        all += next
    }

    private fun here(it: Opened) = it.universe == universe && it.tab == tab

    /** An item follows its page. */
    internal fun saved(textOf: (Item) -> String): List<String> =
        listOf("$universe $tab") +
            Universe.entries.map { "$it ${sections[it] ?: 0}" } +
            all.flatMap { listOfNotNull("$it", it.item?.let { item -> ITEM + textOf(item) }) }

    /** What another version of the app wrote may not be readable: it starts at home. */
    private fun restore(saved: List<String>, itemFrom: (String) -> Item?) {
        if (saved.size <= Universe.entries.size) return
        val (universe, tab) = place(saved.first()) ?: return
        val opened = mutableListOf<Opened>()
        for (line in saved.drop(1 + Universe.entries.size)) {
            if (line.startsWith(ITEM)) {
                val page = opened.removeLastOrNull() ?: return
                opened += page.copy(item = itemFrom(line.removePrefix(ITEM)))
                continue
            }
            val (at, over) = place(line) ?: return
            val rest = line.split(' ', limit = 4)
            val depth = rest.getOrNull(2)?.toIntOrNull() ?: return
            opened += Opened(at, over, depth, rest.getOrNull(3) ?: return)
        }
        // Without what it shows, the page would stay empty.
        opened.removeAll {
            it.item == null && (it.page.startsWith(ITEM) || it.page.startsWith(ALL))
        }
        Universe.entries.forEachIndexed { i, it ->
            sections[it] = saved[i + 1].substringAfter(' ').toIntOrNull() ?: 0
        }
        this.universe = universe
        this.tab = tab
        all += opened
    }

    private fun place(line: String): Pair<Universe, Tab>? {
        val words = line.split(' ')
        val universe = Universe.entries.find { it.name == words[0] } ?: return null
        return Tab.entries.find { it.name == words.getOrNull(1) }?.let { universe to it }
    }
}

/** While something lies over the pages, [onClose] is what back does, from the keyboard too. */
@Composable
internal fun Over(places: Places, onClose: () -> Unit) {
    val latest by rememberUpdatedState(onClose)
    DisposableEffect(places) {
        val close = { latest() }
        places.over = close
        onDispose { if (places.over === close) places.over = null }
    }
}

/** Kept when the screen turns and when Android stops the app. */
@Composable
fun rememberPlaces(library: Library): Places =
    rememberSaveable(
        saver = listSaver({ it.saved(library::textOf) }, { Places(it, library::itemFrom) }),
    ) {
        Places()
    }
