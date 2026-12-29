package org.vehicoule.engine.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Folder
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Marks
import org.vehicoule.api.Played
import org.vehicoule.api.Question
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.engine.Database
import org.vehicoule.engine.Folders

/** Everything in the library that needs no network. [now] is in milliseconds since 1970. */
internal class LocalLibrary(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) : Library {
    override fun shelf(
        shelf: Shelf,
        universe: Universe,
        kinds: Set<Kind>,
        sort: Sort,
    ): Flow<List<Item>> = TODO()

    override suspend fun search(text: String, universe: Universe, limit: Int): List<Item> = TODO()

    override fun details(item: Item): Flow<Details> = TODO()

    override val marks: StateFlow<Marks>
        get() = TODO()

    override suspend fun save(items: List<Item>, saved: Boolean): Unit = TODO()

    override suspend fun like(item: Item, liked: Boolean): Unit = TODO()

    override suspend fun finish(items: List<Item>, finished: Boolean): Unit = TODO()

    override fun lists(universe: Universe): Flow<List<UserList>> = TODO()

    override fun entries(list: ItemId): Flow<List<Entry>> = TODO()

    override suspend fun createList(universe: Universe, title: String, items: List<Item>): ItemId =
        TODO()

    override suspend fun renameList(list: ItemId, title: String): Unit = TODO()

    override suspend fun deleteList(list: ItemId): Unit = TODO()

    override suspend fun addToList(list: ItemId, items: List<Item>): Unit = TODO()

    override suspend fun removeFromList(entries: Set<EntryId>): Unit = TODO()

    override suspend fun moveInList(entry: EntryId, before: EntryId?): Unit = TODO()

    override fun history(universe: Universe): Flow<List<Played>> = TODO()

    override suspend fun clearHistory(): Unit = TODO()

    override val folders: StateFlow<List<Folder>>
        get() = TODO()

    override suspend fun addFolder(location: String, name: String): Unit = TODO()

    override suspend fun removeFolder(location: String): Unit = TODO()

    override suspend fun scan(): Unit = TODO()

    // Block 5.
    override val questions: StateFlow<List<Question>>
        get() = TODO()

    override suspend fun answer(item: ItemId, choice: Item?): Unit = TODO()

    // Block 7.
    override suspend fun share(item: Item): Shared = TODO()

    override suspend fun shareList(list: ItemId): Shared = TODO()

    override suspend fun receive(link: String): Answer<Received> = TODO()

    override suspend fun receive(file: ByteArray): Answer<Received> = TODO()
}
