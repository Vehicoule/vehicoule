package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Engine
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Marks
import org.vehicoule.api.Place
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.Latest
import org.vehicoule.app.Pickers
import org.vehicoule.app.browse.Browsed
import org.vehicoule.app.browse.Ends
import org.vehicoule.app.browse.Search
import org.vehicoule.app.browse.Searches
import org.vehicoule.app.browse.rememberSearches
import org.vehicoule.app.player.playing
import org.vehicoule.app.player.shown
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.added_to_list
import org.vehicoule.app.res.download_started
import org.vehicoule.app.res.kept
import org.vehicoule.app.res.kept_list
import org.vehicoule.app.res.link_copied
import org.vehicoule.app.res.not_done
import org.vehicoule.app.res.queued_last
import org.vehicoule.app.res.queued_next
import org.vehicoule.app.res.taken_out
import org.vehicoule.app.res.undo
import org.vehicoule.app.settings.Backups
import org.vehicoule.app.settings.Sources
import org.vehicoule.app.settings.wordsOf
import org.vehicoule.app.shell.Places
import org.vehicoule.app.shell.newSearch

/** What plays, for the rows that show it: once stopped it is not [shown], and can go on. */
internal data class Now(val item: Item, val playing: Boolean, val shown: Boolean) {
    fun shows(id: ItemId) = shown && item.id == id

    /** Whether it is of this album or by this person. Their own list may not be known yet. */
    fun isOf(inside: Item) =
        item.parent?.id == inside.id || item.creators.any { it.person == inside.id }
}

/**
 * What the screens can do, the same everywhere. What they show about an item, [marks] and [now], is
 * read here once and not in each row.
 */
@Stable
internal class Actions(
    engine: Engine,
    val places: Places,
    private val scope: CoroutineScope,
    marks: State<Marks>,
    now: State<Now?>,
    onDevice: State<Set<ItemId>>,
    private val searches: Searches,
    /** The phone asks then whether it may show notifications. */
    private val onDownload: () -> Unit,
    /** What the system is asked for. */
    val pick: Pickers,
    /** Says what was done, and whether what it offers then was touched. */
    private val say: suspend (what: StringResource, then: StringResource?) -> Boolean,
) {
    val library = engine.library
    private val online = engine.online
    val plugins = engine.plugins
    val settings = engine.settings
    val backups = Backups(settings, pick, scope, ::tell)
    val inbox = Inbox(library, pick.incoming, ::tell)
    val sources = Sources(plugins, library, scope, ::tell)
    val abilities = plugins.abilities
    val marks by marks
    val now by now
    val onDevice by onDevice
    private val player = engine.player
    val downloads = engine.downloads
    private val pages = Latest<Place, Browsed>(Browsed::close)

    /** A page has several of them, and each filter of the library its own. */
    val seen = Latest<String, State<*>>({}, kept = 64)
    private val rests = Latest<ItemId, Rest>(Rest::close)

    /** Changes with the plugins: what they gave has to be asked again. */
    var turn by mutableIntStateOf(0)
        private set

    private val setting = Mutex()

    /**
     * Other plugins, or in another order, or another language, give other pages: those that were
     * kept are let go.
     */
    suspend fun followSources() {
        plugins.installed
            .map { all -> all.filter { it.enabled }.map { it.info.id to it.info.version } }
            .combine(settings.values.map { it.language }, ::Pair)
            .distinctUntilChanged()
            .drop(1)
            .collect {
                pages.clear()
                rests.clear()
                searches.turn()
                turn++
            }
    }

    /** In a folder of the user, not brought by a download: there is nothing to ask for. */
    fun inFolder(id: ItemId) = id in marks.onDevice && id !in onDevice

    fun nameOf(plugin: String) =
        plugins.installed.value.find { it.info.id == plugin }?.info?.name ?: plugin

    /** What the plugins give for a [place], kept so that coming back does not ask them again. */
    fun browse(place: Place) = pages.of(place) { Browsed(online, place, scope) }

    /** What follows the [first] tracks of an item, kept for as long as they are the same. */
    fun rest(id: ItemId, first: ItemList): Rest {
        rests.entries[id]?.takeIf { it.first != first }?.let { rests.forget(id) }
        return rests.of(id) { Rest(online, first, scope) }
    }

    /** The one of a [page], with what it found. */
    fun search(page: String) =
        searches.of(page) { words, asked ->
            Search(library, online, places.universe, scope, words, asked)
        }

    /** The same words and kind in the library alone, in a page of their own. */
    fun search(same: Search) {
        val page = newSearch()
        val _ =
            searches.of(page) { _, _ ->
                Search(library, online, places.universe, scope, same.words, only = same.kind)
            }
        places.open(page)
    }

    /** Without a place to start [at], any of them and in no order. */
    fun play(items: List<Item>, at: Int?) {
        if (items.isNotEmpty())
            player.play(items, at ?: items.indices.random(), shuffled = at == null)
    }

    /** All of [inside], from one of its tracks: what no page has read yet follows too. */
    fun play(inside: Item, from: Item) = player.playAll(inside, from.id)

    /** Plays [items], or goes on with the one of them that was playing. */
    fun toggle(items: List<Item>, on: Boolean) {
        if (!on) player.pause()
        else if (items.any { it.id == now?.item?.id }) goOn { it(items) } else play(items, 0)
    }

    /** All of [inside], also what is not among the [known] ones yet. */
    fun toggle(inside: Item, known: List<Item>, on: Boolean) {
        when {
            !on -> player.pause()
            now?.isOf(inside) == true || known.any { it.id == now?.item?.id } ->
                goOn { with(inside, it) }
            else -> player.playAll(inside)
        }
    }

    /** What was played alone goes on with what comes after it in the [list] it is part of. */
    private fun goOn(list: (what: (List<Item>) -> Unit) -> Unit) {
        val alone = player.queue.value.entries.singleOrNull()
        player.resume()
        if (alone == null) return
        list { items ->
            // All of them when it is not there itself: it is another one of the same person.
            val after = items.drop(items.indexOfFirst { it.id == alone.item.id } + 1)
            // The list may take a moment, and something else play by then.
            val still = player.queue.value.entries.singleOrNull()?.id == alone.id
            if (still && after.isNotEmpty()) player.addLast(after)
        }
    }

    fun shuffle(inside: Item) = player.playAll(inside, shuffled = true)

    /** An album or a playlist brings all it holds. */
    fun next(items: List<Item>) {
        player.addNext(items)
        said(Res.string.queued_next)
    }

    fun last(items: List<Item>) {
        player.addLast(items)
        said(Res.string.queued_last)
    }

    fun radio(item: Item) {
        player.playRadio(item)
    }

    fun download(item: Item) = start(item.id) { downloads.start(item) }

    fun download(list: UserList) = start(list.id) { downloads.startList(list.id) }

    /** What was paused, or went wrong, goes on. */
    private fun start(id: ItemId, download: () -> Unit) {
        onDownload()
        when (downloads.states.value[id]?.status) {
            DownloadStatus.PAUSED,
            DownloadStatus.FAILED -> downloads.resume(setOf(id))
            else -> download()
        }
        said(Res.string.download_started)
    }

    /** From the device alone: they stay where they are in the library. */
    fun removeDownloads(ids: Set<ItemId>) {
        scope.launch { downloads.remove(ids) }
    }

    fun like(item: Item, liked: Boolean) = ask {
        library.like(item, liked)
    }

    fun remove(item: Item) = change { library.save(listOf(item), false) }

    fun add(list: UserList, items: List<Item>) =
        change(Res.string.added_to_list) {
            library.addToList(list.id, items)
        }

    /** A new list opens when it is made empty: there is something to do in it. */
    fun create(universe: Universe, title: String, items: List<Item>) {
        change(if (items.isEmpty()) null else Res.string.added_to_list) {
            val made = library.createList(universe, title, items)
            if (made is Answer.Ok && items.isEmpty()) places.open(pageOf(made.value))
            made
        }
    }

    fun rename(list: UserList, title: String) = change { library.renameList(list.id, title) }

    /** Until its pages are closed. */
    var deleting by mutableStateOf<ItemId?>(null)
        private set

    fun delete(list: UserList) = change {
        deleting = list.id
        try {
            library.deleteList(list.id).also {
                if (it is Answer.Ok) {
                    places.forget(EDIT + list.id.value)
                    places.forget(pageOf(list.id))
                }
            }
        } finally {
            deleting = null
        }
    }

    /** It can be put back before the first of [after] that is still there. */
    fun takeOut(
        list: ItemId,
        entry: Entry,
        after: List<Entry>,
        onWritten: (done: Boolean) -> Unit = {},
    ) {
        scope.launch {
            val out = library.removeFromList(setOf(entry.id))
            onWritten(out is Answer.Ok)
            if (out is Answer.Failed) tell(Res.string.not_done)
            else if (say(Res.string.taken_out, Res.string.undo)) ask { putBack(list, entry, after) }
        }
    }

    private suspend fun putBack(list: ItemId, entry: Entry, after: List<Entry>): Answer<Unit> {
        val added = library.addToList(list, listOf(entry.item))
        if (added is Answer.Failed) return added
        val all = library.entries(list).firstOrNull().orEmpty()
        val there = all.mapTo(HashSet()) { it.id }
        val before = after.find { it.id in there } ?: return added
        val back = all.findLast { it.item.id == entry.item.id } ?: return added
        return library.moveInList(back.id, before.id)
    }

    /** Before another one, or last. */
    fun move(entry: EntryId, before: EntryId?, onWritten: (done: Boolean) -> Unit) = ask {
        library.moveInList(entry, before).also { onWritten(it is Answer.Ok) }
    }

    /** Changes some of the settings, and keeps the others. */
    fun set(change: Preferences.() -> Preferences) = ask {
        // One after the other: each of them writes them all.
        setting.withLock { settings.set(settings.values.value.change()) }
    }

    /** The system shows its own sheet. Where it has none, the link was copied. */
    fun share(item: Item) = send { library.share(item) }

    fun share(list: UserList) = send { library.shareList(list.id) }

    private fun send(what: suspend () -> Answer<Shared>) = ask {
        what().also {
            when (val shared = (it as? Answer.Ok)?.value) {
                null -> {}
                is Shared.Link -> if (pick.shareLink(shared.url)) said(Res.string.link_copied)
                is Shared.File -> pick.shareFile(shared.name, shared.bytes)
            }
        }
    }

    fun play(received: Received) {
        val item = received.items.first()
        if (received.isList || item.kind == Kind.TRACK) play(received.items, 0)
        else player.playAll(item)
    }

    /** A playlist becomes one of the user's. A person is followed, not kept. */
    fun keep(received: Received) {
        val item = received.items.first()
        val name = received.title?.ifBlank { null } ?: item.title
        ask(if (received.isList) Res.string.kept_list else Res.string.kept) {
            when {
                received.isList -> library.createList(item.universe, name, received.items)
                item.kind == Kind.PERSON -> library.like(item, true)
                else -> library.save(listOf(item), true)
            }
        }
    }

    fun answer(item: Item, choice: Item?, onFailed: () -> Unit) = ask {
        library.answer(item.id, choice).also { if (it is Answer.Failed) onFailed() }
    }

    fun pin(item: Item, pinned: Boolean) = ask { library.pin(item, pinned) }

    fun pin(list: ItemId, pinned: Boolean) = ask { library.pinList(list, pinned) }

    fun clearHistory() {
        val universe = places.universe
        ask { library.clearHistory(universe) }
    }

    /** What a list holds, for what is done with all of it at once. */
    fun with(list: UserList, what: (List<Item>) -> Unit) {
        scope.launch {
            some(library.entries(list.id).firstOrNull().orEmpty().map(Entry::item), what)
        }
    }

    /** What a whole album holds, once it is known. */
    fun with(item: Item, what: (List<Item>) -> Unit) {
        scope.launch {
            val details = library.details(item).firstOrNull { !it.loading }
            // A part of it alone would pass for the whole.
            details?.missing?.let {
                return@launch tell(wordsOf(it))
            }
            var list = details?.content ?: ItemList(emptyList())
            val ends = Ends()
            while (true) {
                val next = list.next ?: break
                when (val answer = online.more(next)) {
                    is Answer.Ok -> {
                        val more = answer.value
                        list = (list + more).copy(next = ends.after(next, more.next))
                    }
                    is Answer.Failed -> return@launch tell(wordsOf(answer.problem))
                }
            }
            some(list.items, what)
        }
    }

    /** Nothing was found, or nothing answered: no word says that it was done. */
    private suspend fun some(items: List<Item>, what: (List<Item>) -> Unit) {
        if (items.isEmpty()) tell(Res.string.not_done) else what(items)
    }

    /** The search that is open shows some of what this changes. */
    private fun change(done: StringResource? = null, what: suspend () -> Answer<*>) =
        ask(done) { what().also { searches.lookAgain() } }

    private fun ask(done: StringResource? = null, what: suspend () -> Answer<*>) {
        scope.launch {
            val answer = what()
            if (answer is Answer.Failed) tell(wordsOf(answer.problem))
            else if (done != null) tell(done)
        }
    }

    private suspend fun tell(what: StringResource) {
        val _ = say(what, null)
    }

    private fun said(what: StringResource) {
        scope.launch { tell(what) }
    }
}

/** Why some of its tracks are not known. Those no source has any more are not waited for. */
internal val Details.missing: Problem?
    get() {
        val known = content.items.size
        val lost = problem == Problem.NOT_FOUND || problem == Problem.UNAVAILABLE
        return problem?.takeIf { known == 0 || !lost && known < (item.count ?: 0) }
    }

internal val LocalActions = staticCompositionLocalOf<Actions> { error("Only inside the shell") }

@Composable
internal fun rememberActions(
    engine: Engine,
    places: Places,
    pick: Pickers,
    onDownload: () -> Unit,
    say: suspend (StringResource, StringResource?) -> Boolean,
): Actions {
    val scope = rememberCoroutineScope()
    val marks = engine.library.marks.collectAsState()
    val now =
        remember(engine) { engine.player.state.map(::nowOf).distinctUntilChanged() }
            .collectAsState(nowOf(engine.player.state.value))
    // They move all the time while something is downloaded: the rows only care about the end.
    val onDevice =
        remember(engine) { engine.downloads.states.map(::doneOf).distinctUntilChanged() }
            .collectAsState(doneOf(engine.downloads.states.value))
    val searches = rememberSearches()
    val download by rememberUpdatedState(onDownload)
    val actions =
        remember(engine, places) {
            Actions(
                engine,
                places,
                scope,
                marks,
                now,
                onDevice,
                searches,
                { download() },
                pick,
                say,
            )
        }
    LaunchedEffect(actions) { actions.followSources() }
    return actions
}

private fun doneOf(states: Map<ItemId, Download>) =
    states.filterValues { it.status == DownloadStatus.DONE }.keys

/** Whether one of [items] plays, or one of [inside]. Only said again when the answer changes. */
@Composable
internal fun playing(items: List<Item>, inside: Item? = null): Boolean {
    val actions = LocalActions.current
    val ids = remember(items) { items.mapTo(HashSet()) { it.id } }
    val playing by
        remember(actions, ids, inside) {
            derivedStateOf {
                val now = actions.now
                now?.playing == true && (now.item.id in ids || inside?.let(now::isOf) == true)
            }
        }
    return playing
}

private fun nowOf(state: PlayerState) =
    state.current?.let {
        Now(it.item, state.playing, state.shown != null)
    }
