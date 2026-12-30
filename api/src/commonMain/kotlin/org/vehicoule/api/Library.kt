package org.vehicoule.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What the user has, and what they did with it. Works without network, except where said. */
interface Library {
    fun shelf(
        shelf: Shelf,
        universe: Universe,
        kinds: Set<Kind> = emptySet(),
        sort: Sort = Sort.ADDED,
    ): Flow<List<Item>>

    /** As the user types. Best first. */
    suspend fun search(text: String, universe: Universe, limit: Int = 50): List<Item>

    /** What the device knows at once, then what a plugin adds. */
    fun details(item: Item): Flow<Details>

    /** Hearts, ticks and progress, apart from the lists so that a tap never rebuilds them. */
    val marks: StateFlow<Marks>

    suspend fun save(items: List<Item>, saved: Boolean)

    /** On a person, this is following. */
    suspend fun like(item: Item, liked: Boolean)

    suspend fun finish(items: List<Item>, finished: Boolean)

    // Lists made by the user.
    fun lists(universe: Universe): Flow<List<UserList>>

    fun entries(list: ItemId): Flow<List<Entry>>

    suspend fun createList(
        universe: Universe,
        title: String,
        items: List<Item> = emptyList(),
    ): ItemId

    suspend fun renameList(list: ItemId, title: String)

    suspend fun deleteList(list: ItemId)

    suspend fun addToList(list: ItemId, items: List<Item>)

    suspend fun removeFromList(entries: Set<EntryId>)

    /** Null puts it last. */
    suspend fun moveInList(entry: EntryId, before: EntryId?)

    fun history(universe: Universe): Flow<List<Played>>

    suspend fun clearHistory()

    // Folders of the device. A location is what the system's folder picker gave.
    val folders: StateFlow<List<Folder>>

    /** One inside a folder already there adds nothing; one around others takes their place. */
    suspend fun addFolder(location: String, name: String)

    suspend fun removeFolder(location: String)

    suspend fun scan()

    // After a change of provider.
    /** Items that nothing can open yet, and whose match is doubtful. They are never played. */
    val questions: StateFlow<List<Question>>

    /** Null: none of them. Remembered either way. */
    suspend fun answer(item: ItemId, choice: Item?)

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
    DOWNLOADED,
    RESUME,
    RECENT,
    MOST_PLAYED,
    SUGGESTED,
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

data class Played(val item: Item, val atMs: Long)

data class Folder(val location: String, val name: String, val state: FolderState, val files: Int)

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
