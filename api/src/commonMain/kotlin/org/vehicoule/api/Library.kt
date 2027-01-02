package org.vehicoule.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the user has, and what they did with it. Works without network, except where said. An edit
 * writes all of it, or nothing and answers [Problem.NO_SPACE].
 */
interface Library {
    fun shelf(
        shelf: Shelf,
        universe: Universe,
        kinds: Set<Kind> = emptySet(),
        sort: Sort = Sort.ADDED,
    ): Flow<List<Item>>

    /**
     * The same all day: what was played or liked since [dayMs], when the day began for the user,
     * does not count yet.
     */
    fun suggestions(universe: Universe, dayMs: Long): Flow<Suggestions>

    /**
     * As the user types. Best first: at most [limit] of each of the [kinds], or in all without any.
     */
    suspend fun search(
        text: String,
        universe: Universe,
        kinds: Set<Kind> = emptySet(),
        limit: Int = 50,
    ): List<Item>

    /** The user's own lists with these words in their title. */
    suspend fun searchLists(text: String, universe: Universe): List<UserList>

    /** What the device knows at once, then what a plugin adds. */
    fun details(item: Item): Flow<Details>

    /** Hearts, ticks and progress, apart from the lists so that a tap never rebuilds them. */
    val marks: StateFlow<Marks>

    suspend fun save(items: List<Item>, saved: Boolean): Answer<Unit>

    /**
     * On a person, this is following. Liking anything else also saves it; taking the like back does
     * not remove it.
     */
    suspend fun like(item: Item, liked: Boolean): Answer<Unit>

    suspend fun finish(items: List<Item>, finished: Boolean): Answer<Unit>

    // Lists made by the user.
    fun lists(universe: Universe): Flow<List<UserList>>

    fun entries(list: ItemId): Flow<List<Entry>>

    /** The lists where [item] already is. */
    fun listsWith(item: ItemId): Flow<Set<ItemId>>

    suspend fun createList(
        universe: Universe,
        title: String,
        items: List<Item> = emptyList(),
    ): Answer<ItemId>

    suspend fun renameList(list: ItemId, title: String): Answer<Unit>

    suspend fun deleteList(list: ItemId): Answer<Unit>

    suspend fun addToList(list: ItemId, items: List<Item>): Answer<Unit>

    suspend fun removeFromList(entries: Set<EntryId>): Answer<Unit>

    /** Null puts it last. */
    suspend fun moveInList(entry: EntryId, before: EntryId?): Answer<Unit>

    /** What the user keeps at hand in the sidebar, in the order it was added. */
    fun pins(universe: Universe): Flow<List<Pin>>

    suspend fun pin(item: Item, pinned: Boolean): Answer<Unit>

    suspend fun pinList(list: ItemId, pinned: Boolean): Answer<Unit>

    fun history(universe: Universe): Flow<List<Played>>

    suspend fun clearHistory(universe: Universe): Answer<Unit>

    // Folders of the device. A location is what the system's folder picker gave.
    val folders: StateFlow<List<Folder>>

    /** One inside a folder already there adds nothing; one around others takes their place. */
    suspend fun addFolder(location: String, name: String): Answer<Unit>

    suspend fun removeFolder(location: String): Answer<Unit>

    suspend fun scan(): Answer<Unit>

    // After a change of provider.
    /** Items that nothing can open yet, and whose match is doubtful. They are never played. */
    val questions: StateFlow<List<Question>>

    /** Null: none of them. Remembered either way. */
    suspend fun answer(item: ItemId, choice: Item?): Answer<Unit>

    // For the screens.
    /**
     * The picture at an address of [Cover], from the device when it is there, else from the
     * network.
     */
    suspend fun cover(address: String): Answer<ByteArray>

    /** All of [item] as text, to open its page again after the system stopped the app. */
    fun textOf(item: Item): String

    /** Null when it cannot be read, or was written by another version. */
    fun itemFrom(text: String): Item?

    /** The letter a title is under when sorted: É is under E. A digit or a sign is under #. */
    fun letterOf(title: String): String

    // Sharing.
    /** Asks a plugin for the titles of an online playlist. The rest needs no network. */
    suspend fun share(item: Item): Answer<Shared>

    suspend fun shareList(list: ItemId): Answer<Shared>

    /** Reads a link. No network: opening the item then finds it with the user's own plugins. */
    suspend fun receive(link: String): Answer<Received>

    suspend fun receive(file: ByteArray): Answer<Received>
}

enum class Shelf {
    SAVED,
    LIKED,
    /** Finished: items, and albums downloaded as a whole. */
    DOWNLOADED,
    /** Asked for and not finished: albums, and songs asked for alone. */
    DOWNLOADING,
    /** Who made what is saved, and those the user follows. */
    PEOPLE,
    RESUME,
    RECENT,
    MOST_PLAYED,
}

enum class Sort {
    ADDED,
    TITLE,
    CREATOR,
}

data class Marks(
    val saved: Set<ItemId> = emptySet(),
    val liked: Set<ItemId> = emptySet(),
    val finished: Set<ItemId> = emptySet(),
    /** Nothing can open them now: file gone, no plugin has them. */
    val unavailable: Set<ItemId> = emptySet(),
    /**
     * On the device: they open without network. An album too, when a folder holds all we know of
     * it.
     */
    val onDevice: Set<ItemId> = emptySet(),
    /** Between 0 and 1. */
    val progress: Map<ItemId, Float> = emptyMap(),
)

data class Details(
    val item: Item,
    val description: String? = null,
    /** Tracks, seasons, episodes, volumes, chapters, in order. */
    val content: ItemList = ItemList(emptyList()),
    val rows: List<Row> = emptyList(),
    val loading: Boolean = false,
    val problem: Problem? = null,
)

data class UserList(
    val id: ItemId,
    val universe: Universe,
    val title: String,
    val count: Int,
    /** Up to four, from its first items. */
    val covers: List<Cover>,
)

sealed interface Pin {
    data class OfItem(val item: Item) : Pin

    data class OfList(val list: UserList) : Pin
}

data class Played(val item: Item, val atMs: Long)

data class Folder(
    val location: String,
    val name: String,
    val state: FolderState,
    val files: Int,
    /** While it is scanned: how many files there are to read, [files] being those read so far. */
    val found: Int? = null,
)

enum class FolderState {
    READY,
    SCANNING,
    ACCESS_LOST,
    FAILED,
}

data class Question(val item: Item, val choices: List<Item>)

sealed interface Shared {
    data class Link(val url: String) : Shared

    /** Too long for a link. */
    class File(val name: String, val bytes: ByteArray) : Shared
}

/** One item, or a list with its [title]. */
data class Received(val title: String?, val items: List<Item>)
