package org.vehicoule.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What the plugins answer, all together. Each flow grows as they do, then says it is complete. */
interface Online {
    /** Whether the device has a network. Nothing says that a server answers. */
    val connected: StateFlow<Boolean>

    /** On submit. Results follow the user's order of plugins, the same item only once. */
    fun search(text: String, universe: Universe, kinds: Set<Kind> = emptySet()): Flow<Found>

    fun page(place: Place): Flow<Page>

    suspend fun more(next: Next): Answer<ItemList>

    suspend fun morePage(next: Next): Answer<Page>

    suspend fun lyrics(item: Item): Answer<Lyrics>

    /** All that the plugins know under that name, the likeliest first. */
    suspend fun lyricsVersions(item: Item): Answer<List<LyricsVersion>>

    /** What the user corrects stays: no plugin replaces it. */
    suspend fun chooseLyrics(item: Item, version: LyricsVersion): Answer<Lyrics>

    /**
     * From a file of the user, with times or not. Not found when there is nothing to read in it.
     */
    suspend fun readLyrics(item: Item, file: ByteArray): Answer<Lyrics>

    /** All the lines come that much [laterMs] than their text says, or earlier. */
    suspend fun moveLyrics(item: Item, laterMs: Long): Answer<Lyrics>
}

sealed interface Place {
    data class Home(val universe: Universe) : Place

    data class Explore(val universe: Universe) : Place

    /** A category, or the whole of a row. */
    data class Inside(val universe: Universe, val title: String, val source: Source) : Place
}

data class Found(
    val list: ItemList = ItemList(emptyList()),
    val loading: Boolean = false,
    val problems: List<PluginProblem> = emptyList(),
)

data class Page(
    val rows: List<Row> = emptyList(),
    val categories: List<Category> = emptyList(),
    val next: Next? = null,
    val loading: Boolean = false,
    val problems: List<PluginProblem> = emptyList(),
) {
    /**
     * With the page that followed. A row that goes on has the title of the last one: they become
     * one, each item once.
     */
    operator fun plus(more: Page): Page {
        val last = rows.lastOrNull()
        val first = more.rows.firstOrNull()
        val rows =
            if (last == null || first == null || !last.goesOnWith(first)) rows + more.rows
            else {
                val items = (last.items + first.items).distinctBy { it.id }
                rows.dropLast(1) + last.copy(items = items) + more.rows.drop(1)
            }
        return more.copy(
            rows = rows,
            categories = (categories + more.categories).distinctBy { it.place.source },
            problems = (problems + more.problems).distinct(),
        )
    }

    /** Without a title, a row is named after what it holds: another kind is another row. */
    private fun Row.goesOnWith(next: Row) =
        title == next.title &&
            (title.isNotEmpty() || items.firstOrNull()?.kind == next.items.firstOrNull()?.kind)
}

data class Category(val place: Place.Inside, val cover: Cover? = null)

sealed interface Lyrics {
    /** The [lines] have already moved by [laterMs]. */
    data class Synced(val lines: List<Line>, val laterMs: Long = 0) : Lyrics

    data class Plain(val text: String) : Lyrics

    data object Instrumental : Lyrics

    data class Line(val startMs: Long, val text: String, val words: List<Word> = emptyList())

    data class Word(val startMs: Long, val text: String)
}

/** [text] is what its plugin gave, times included when it is [synced]. */
data class LyricsVersion(
    val title: String,
    val creators: List<String>,
    val durationMs: Long?,
    val synced: Boolean,
    val text: String,
    /** The one that is shown now. */
    val current: Boolean = false,
)
