package org.vehicoule.api

import kotlinx.coroutines.flow.Flow

/** What the plugins answer, all together. Each flow grows as they do, then says it is complete. */
interface Online {
    /** On submit. Results follow the user's order of plugins, the same item only once. */
    fun search(text: String, universe: Universe, kinds: Set<Kind> = emptySet()): Flow<Found>

    fun page(place: Place): Flow<Page>

    suspend fun more(next: Next): Answer<ItemList>

    suspend fun morePage(next: Next): Answer<Page>

    suspend fun lyrics(item: Item): Answer<Lyrics>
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
)

data class Category(val place: Place.Inside, val cover: Cover? = null)

sealed interface Lyrics {
    data class Synced(val lines: List<Line>) : Lyrics

    data class Plain(val text: String) : Lyrics

    data object Instrumental : Lyrics

    data class Line(val startMs: Long, val text: String, val words: List<Word> = emptyList())

    data class Word(val startMs: Long, val text: String)
}
