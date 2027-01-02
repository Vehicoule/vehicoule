package org.vehicoule.engine.library

import kotlin.time.Duration.Companion.seconds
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
import kotlinx.coroutines.flow.conflate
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
import org.vehicoule.api.Problem
import org.vehicoule.api.Question
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Suggestions
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.engine.Database
import org.vehicoule.engine.Folders
import org.vehicoule.engine.clearPlays
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.keep
import org.vehicoule.engine.online.Local
import org.vehicoule.engine.online.OnlineLibrary
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.sharing.Sharer
import org.vehicoule.engine.written

/** The library. All of it works without [online]. [now] is in milliseconds since 1970. */
internal class LocalLibrary(
    private val database: Database,
    private val device: Folders,
    private val scope: CoroutineScope,
    private val online: OnlineLibrary? = null,
    private val sharer: Sharer = Sharer(database, plugins = null, runner = null),
    private val covers: Covers? = null,
    private val now: () -> Long,
) : Library {
    private val done = Answer.Ok(Unit)
    private val noCover = Answer.Failed(Problem.NOT_FOUND)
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
                Shelf.DOWNLOADED,
                Shelf.DOWNLOADING ->
                    arrayOf(
                        "item",
                        "creator",
                        "code",
                        "download",
                        "download_group",
                        "download_reason",
                    )
                Shelf.PEOPLE -> arrayOf("item", "creator", "code", "mark")
                Shelf.RESUME -> arrayOf("item", "creator", "code", "progress", "mark")
                Shelf.RECENT,
                Shelf.MOST_PLAYED -> arrayOf("item", "creator", "code", "play")
            }
        return database.watch(*tables) { readShelf(shelf, universe, kinds, sort) }
    }

    override fun suggestions(universe: Universe, dayMs: Long): Flow<Suggestions> = flow {
        // What nothing can open is known with them.
        marksRead.await()
        emitAll(
            combine(
                    database.changes(
                        "item",
                        "creator",
                        "code",
                        "source",
                        "plugin",
                        "plugin_version",
                    ),
                    // Each song that is played writes there, and changes nothing before tomorrow.
                    database
                        .changes("mark", "play")
                        .map {
                            database.read { libraryQueries.suggestedFrom(dayMs).executeAsOne() }
                        }
                        .distinctUntilChanged(),
                    marks.map { it.unavailable }.distinctUntilChanged(),
                ) { _, _, _ ->
                }
                .conflate()
                .transform {
                    emit(
                        database.read {
                            readSuggestions(
                                universe,
                                dayMs,
                                online?.openers(this).orEmpty(),
                                online?.describers(this).orEmpty(),
                            )
                        },
                    )
                    // A scan writes hundreds of times in a row, and this reads the whole library.
                    var rest = 5
                    do delay(1.seconds) while (--rest > 0 && database.scanOrRestore.isLocked)
                }
                .distinctUntilChanged(),
        )
    }

    /** A like also writes to the marks: only a change of membership, order or item rebuilds it. */
    private fun savedShelf(universe: Universe, kinds: Set<Kind>, sort: Sort): Flow<List<Item>> =
        flow {
            var loaded = -1L
            var ids = emptyList<String>()
            var items = emptyList<Item>()
            emitAll(
                combine(database.changes("item", "creator", "code"), database.changes("mark")) {
                        version,
                        _ ->
                        database.use {
                            // Compared with what was shown last: between two reads, an item may
                            // leave and come back.
                            val found = savedIds(universe, kinds, sort)
                            if (version != loaded || found != ids) {
                                items = readShelf(Shelf.SAVED, universe, kinds, sort)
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
        return searchGate.run { database.read { searchLibrary(text, universe, kinds, limit) } }
    }

    override fun details(item: Item): Flow<Details> {
        val local = localDetails(item)
        return online?.details(item, local) ?: local.map { it.details }
    }

    /** All of an album, even when some of its files are here. */
    fun whole(item: Item): Flow<Details> {
        val local = localDetails(item)
        return online?.whole(item, local) ?: local.map { it.details }
    }

    private fun localDetails(item: Item): Flow<Local> {
        val tables =
            if (item.kind == Kind.PERSON) arrayOf("item", "creator", "code", "play")
            else arrayOf("item", "creator", "code", "download_reason")
        return database.watch("source", "file", "folder", *tables) {
            readDetails(item).let { Local(it, hasPresentFiles(it)) }
        }
    }

    override val marks: StateFlow<Marks> = run {
        var loaded = -1L
        var previous = Marks()
        var rest = TimeSource.Monotonic.markNow()
        val entries =
            database.changes("item", "mark", "file", "folder", "download", "source", "plugin")
        combine(entries, database.changes("progress")) { version, _ ->
                // A scan writes hundreds of times in a row, and this reads the whole library.
                if (version != loaded && database.scanOrRestore.isLocked) delay(-rest.elapsedNow())
                database.use {
                    val start = TimeSource.Monotonic.markNow()
                    val progress = readProgress()
                    // A reset may be the first notification of a simultaneous finish. Read both
                    // together, just as when a new item and its availability first appear.
                    if (version != loaded || previous.progress.keys.any { it !in progress }) {
                        previous =
                            readMarks()
                                .copy(
                                    unavailable = readUnavailable(online?.openers(this).orEmpty()),
                                    onDevice = readOnDevice(),
                                )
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
        val id = keep(item).value
        if (liked) {
            libraryQueries.markLiked(id, now())
            if (item.kind != Kind.PERSON) libraryQueries.markSaved(id, now())
        } else libraryQueries.unmarkLiked(id)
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

    override suspend fun searchLists(text: String, universe: Universe): List<UserList> {
        val words = fold(text).split(' ').filter(String::isNotEmpty)
        if (words.isEmpty()) return emptyList()
        return database.read {
            readLists(universe) { title -> fold(title).let { name -> words.all { it in name } } }
        }
    }

    override fun listsWith(item: ItemId): Flow<Set<ItemId>> =
        database.watch("user_list_entry", "merged") {
            listsQueries.listsWith(item.value).executeAsList().mapTo(HashSet(), ::ItemId)
        }

    override suspend fun createList(
        universe: Universe,
        title: String,
        items: List<Item>,
    ): Answer<ItemId> {
        val clean = cleanText(title).trim()
        if (clean.isEmpty()) return Answer.Failed(Problem.UNAVAILABLE)
        return edit { createUserList(universe, clean, items, now()) }
    }

    override suspend fun renameList(list: ItemId, title: String): Answer<Unit> {
        val clean = cleanText(title).trim()
        if (clean.isEmpty()) return Answer.Failed(Problem.UNAVAILABLE)
        return edit { listsQueries.renameList(clean, now(), list.value) }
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

    override suspend fun clearHistory(universe: Universe): Answer<Unit> = edit {
        clearPlays(universe)
    }

    override suspend fun cover(address: String): Answer<ByteArray> =
        withContext(Dispatchers.Default) { covers?.read(address) ?: noCover }

    override fun textOf(item: Item): String = org.vehicoule.engine.library.textOf(item)

    override fun itemFrom(text: String): Item? = org.vehicoule.engine.library.itemFrom(text)

    override fun letterOf(title: String): String = letter(title)

    override val folders: StateFlow<List<Folder>> =
        combine(database.changes("folder", "file"), scanner.scanning) { _, active -> active }
            .map { active ->
                database
                    .use { folderQueries.folders().executeAsList() }
                    .map { row ->
                        val state =
                            when {
                                row.location == active?.folder -> FolderState.SCANNING
                                row.problem == "access_lost" -> FolderState.ACCESS_LOST
                                row.problem != null -> FolderState.FAILED
                                else -> FolderState.READY
                            }
                        val files = row.present_files.toInt()
                        val found = active?.takeIf { it.folder == row.location }?.found
                        Folder(row.location, row.name, state, files, found)
                    }
            }
            .distinctUntilChanged()
            .transform {
                emit(it)
                foldersRead.complete(Unit)
            }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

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
