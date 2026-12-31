package org.vehicoule.engine.library

import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Folder
import org.vehicoule.api.FolderState
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Marks
import org.vehicoule.api.Pin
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
import org.vehicoule.engine.clearPlays
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.keep
import org.vehicoule.engine.online.OnlineLibrary
import org.vehicoule.engine.sharing.Sharer
import org.vehicoule.engine.written

/** The library. All of it works without [online]. [now] is in milliseconds since 1970. */
internal class LocalLibrary(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val online: OnlineLibrary? = null,
    private val sharer: Sharer = Sharer(database, plugins = null, runner = null),
    private val now: () -> Long,
) : Library {
    private val done = Answer.Ok(Unit)
    private val searchGate = SearchGate()
    private val marksRead = CompletableDeferred<Unit>()
    private val foldersRead = CompletableDeferred<Unit>()
    private val scanner = ScanCoordinator(database, device, scope, now)

    /** Returns once [marks] and [folders] were read. */
    suspend fun ready() {
        marksRead.await()
        foldersRead.await()
    }

    override fun shelf(
        shelf: Shelf,
        universe: Universe,
        kinds: Set<Kind>,
        sort: Sort,
    ): Flow<List<Item>> {
        if (shelf == Shelf.SAVED) return savedShelf(universe, kinds, sort)
        val tables =
            when (shelf) {
                Shelf.SAVED,
                Shelf.LIKED -> arrayOf("item", "creator", "code", "mark")
                Shelf.DOWNLOADED -> arrayOf("item", "creator", "code", "download")
                Shelf.RESUME -> arrayOf("item", "creator", "code", "progress", "mark")
                Shelf.RECENT,
                Shelf.MOST_PLAYED -> arrayOf("item", "creator", "code", "play")
                Shelf.SUGGESTED -> arrayOf("item", "creator", "code", "mark", "play")
                Shelf.DOWNLOADING,
                Shelf.PEOPLE -> TODO()
            }
        if (shelf != Shelf.SUGGESTED)
            return database.watch(*tables) { readShelf(shelf, universe, kinds, sort, now()) }
        // Its 30 days also end while nothing is written.
        val hours = flow {
            while (true) {
                emit(Unit)
                delay(1.hours)
            }
        }
        var writes = 0L
        return combine(database.watch(*tables) { ++writes }, hours) { _, _ ->
                database.use { readShelf(shelf, universe, kinds, sort, now()) }
            }
            .distinctUntilChanged()
    }

    /** A like also writes to the marks: only a change of membership, order or item rebuilds it. */
    private fun savedShelf(universe: Universe, kinds: Set<Kind>, sort: Sort): Flow<List<Item>> =
        flow {
            var revision = 0L
            var likes = 0L
            var loaded = -1L
            var ids = emptyList<String>()
            var items = emptyList<Item>()
            val changes = database.watch("item", "creator", "code") { ++revision }
            emitAll(
                combine(changes, database.watch("mark") { ++likes }) { version, _ ->
                        database.use {
                            // Compared with what was shown last: between two reads, an item may
                            // leave and come back.
                            val found = savedIds(universe, kinds, sort)
                            if (version != loaded || found != ids) {
                                items = readShelf(Shelf.SAVED, universe, kinds, sort, now())
                                ids = found
                                loaded = version
                            }
                            items
                        }
                    }
                    .distinctUntilChanged(),
            )
        }

    override suspend fun search(
        text: String,
        universe: Universe,
        kinds: Set<Kind>,
        limit: Int,
    ): List<Item> {
        if (text.isBlank() || limit <= 0) return emptyList()
        return searchGate.run { database.read { searchLibrary(text, universe, limit) } }
    }

    override fun details(item: Item): Flow<Details> {
        val tables =
            if (item.kind == Kind.PERSON) arrayOf("item", "creator", "code", "play")
            else arrayOf("item", "creator", "code")
        val local = database.watch("source", *tables) { readDetails(item) }
        return online?.details(item, local) ?: local
    }

    override val marks: StateFlow<Marks> = run {
        var revision = 0L
        var position = 0L
        var loaded = -1L
        var previous = Marks()
        var rest = TimeSource.Monotonic.markNow()
        val entries =
            database.watch("item", "mark", "file", "folder", "download", "source", "plugin") {
                ++revision
            }
        combine(entries, database.watch("progress") { ++position }) { version, _ ->
                // A scan writes hundreds of times in a row, and this reads the whole library.
                if (version != loaded && database.scanOrRestore.isLocked) delay(-rest.elapsedNow())
                database.use {
                    val start = TimeSource.Monotonic.markNow()
                    val progress = readProgress()
                    // A reset may be the first notification of a simultaneous finish. Read both
                    // together, just as when a new item and its availability first appear.
                    if (version != loaded || previous.progress.keys.any { it !in progress }) {
                        previous = readMarks().copy(unavailable = readUnavailable())
                        loaded = version
                        rest = TimeSource.Monotonic.markNow() + start.elapsedNow() * 4
                    }
                    previous.copy(progress = progress).also { previous = it }
                }
            }
            .transform {
                emit(it)
                marksRead.complete(Unit)
            }
            .stateIn(scope, SharingStarted.Eagerly, Marks())
    }

    private suspend fun <T : Any> edit(block: Tables.() -> T) = written { database.use(block) }

    override suspend fun save(items: List<Item>, saved: Boolean): Answer<Unit> {
        if (items.isEmpty()) return done
        return edit {
            val t = now()
            for (item in items) {
                val id = keep(item)
                if (saved) libraryQueries.markSaved(id.value, t)
                else libraryQueries.unmarkSaved(id.value)
            }
        }
    }

    override suspend fun like(item: Item, liked: Boolean): Answer<Unit> = edit {
        val id = keep(item)
        if (liked) libraryQueries.markLiked(id.value, now())
        else libraryQueries.unmarkLiked(id.value)
    }

    override suspend fun finish(items: List<Item>, finished: Boolean): Answer<Unit> {
        if (items.isEmpty()) return done
        return edit {
            val t = now()
            for (item in items) {
                val id = keep(item)
                if (finished) {
                    libraryQueries.markFinished(id.value, t)
                    libraryQueries.resetProgress(t, id.value)
                } else {
                    libraryQueries.unmarkFinished(id.value)
                }
            }
        }
    }

    override fun lists(universe: Universe): Flow<List<UserList>> =
        database.watch("user_list", "user_list_entry", "item") { readLists(universe) }

    override fun entries(list: ItemId): Flow<List<Entry>> =
        database.watch("user_list_entry", "item", "creator", "code") { readEntries(list) }

    override suspend fun createList(
        universe: Universe,
        title: String,
        items: List<Item>,
    ): Answer<ItemId> = edit { createUserList(universe, title, items, now()) }

    override suspend fun renameList(list: ItemId, title: String): Answer<Unit> = edit {
        listsQueries.renameList(title, now(), list.value)
    }

    override suspend fun deleteList(list: ItemId): Answer<Unit> = edit {
        listsQueries.deleteList(list.value)
    }

    override suspend fun addToList(list: ItemId, items: List<Item>): Answer<Unit> =
        if (items.isEmpty()) done else edit { addItemsToList(list, items, now()) }

    override suspend fun removeFromList(entries: Set<EntryId>): Answer<Unit> =
        if (entries.isEmpty()) done else edit { removeEntriesFromList(entries, now()) }

    override suspend fun moveInList(entry: EntryId, before: EntryId?): Answer<Unit> =
        if (entry == before) done else edit { moveEntryInList(entry, before, now()) }

    override fun pins(universe: Universe): Flow<List<Pin>> =
        database.watch("pin", "user_list", "user_list_entry", "item", "creator", "code") {
            readPins(universe)
        }

    override suspend fun pin(item: Item, pinned: Boolean): Answer<Unit> = edit {
        val id = keep(item).value
        if (pinned) listsQueries.pinItem(id) else listsQueries.unpinItem(id)
    }

    override suspend fun pinList(list: ItemId, pinned: Boolean): Answer<Unit> = edit {
        if (pinned) listsQueries.pinList(list.value) else listsQueries.unpinList(list.value)
    }

    override fun history(universe: Universe): Flow<List<Played>> =
        database.watch("play", "item", "creator", "code") { readHistory(universe) }

    override suspend fun clearHistory(universe: Universe): Answer<Unit> = edit { clearPlays() }

    override suspend fun searchLists(text: String, universe: Universe): List<UserList> = TODO()

    override fun listsWith(item: ItemId): Flow<Set<ItemId>> = TODO()

    override suspend fun cover(address: String): Answer<ByteArray> = TODO()

    override fun textOf(item: Item): String = TODO()

    override fun itemFrom(text: String): Item? = TODO()

    override fun letterOf(title: String): String = TODO()

    override val folders: StateFlow<List<Folder>> = run {
        var tick = 0L
        combine(database.watch("folder", "file") { ++tick }, scanner.scanning) { _, active ->
                active
            }
            .map { active ->
                database
                    .use { folderQueries.folders().executeAsList() }
                    .map { row ->
                        val state =
                            when {
                                row.location == active -> FolderState.SCANNING
                                row.problem == "access_lost" -> FolderState.ACCESS_LOST
                                row.problem != null -> FolderState.FAILED
                                else -> FolderState.READY
                            }
                        Folder(row.location, row.name, state, row.present_files.toInt())
                    }
            }
            .distinctUntilChanged()
            .transform {
                emit(it)
                foldersRead.complete(Unit)
            }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    override suspend fun addFolder(location: String, name: String) = written {
        scanner.addFolder(location, name)
    }

    override suspend fun removeFolder(location: String) = written { scanner.removeFolder(location) }

    override suspend fun scan() = written { scanner.scanAll() }

    override val questions: StateFlow<List<Question>> =
        online?.questions ?: MutableStateFlow(emptyList())

    override suspend fun answer(item: ItemId, choice: Item?): Answer<Unit> =
        if (online == null) done else written { online.answer(item, choice) }

    override suspend fun share(item: Item): Answer<Shared> =
        withContext(Dispatchers.Default) { sharer.share(item) }

    override suspend fun shareList(list: ItemId): Answer<Shared> =
        withContext(Dispatchers.Default) { sharer.shareList(list) }

    override suspend fun receive(link: String): Answer<Received> =
        withContext(Dispatchers.Default) { sharer.receive(link) }

    override suspend fun receive(file: ByteArray): Answer<Received> =
        withContext(Dispatchers.Default) { sharer.receive(file) }
}
