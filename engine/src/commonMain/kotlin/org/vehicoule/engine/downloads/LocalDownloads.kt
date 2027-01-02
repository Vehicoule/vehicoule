package org.vehicoule.engine.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import org.vehicoule.api.Answer
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Downloads
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Storage
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.Network
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.Talk
import org.vehicoule.engine.backup.preferences
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.known
import org.vehicoule.engine.library.LocalLibrary
import org.vehicoule.engine.online.LocalOnline
import org.vehicoule.engine.online.PluginOpener
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.unlessFull

/**
 * One coroutine decides, one thing at a time, and alone touches the rows. An [ItemTransfer] only
 * moves bytes and asks it for the rest. When it stops one, it waits for the end of it before going
 * on.
 */
internal class LocalDownloads(
    private val database: Database,
    val files: OwnFiles,
    private val network: Network,
    private val library: LocalLibrary,
    val online: LocalOnline,
    val opener: PluginOpener,
    scope: CoroutineScope,
    private val now: () -> Long,
) : Downloads {
    private val current = MutableStateFlow(emptyMap<ItemId, Download>())
    override val states: StateFlow<Map<ItemId, Download>> = current.asStateFlow()
    private val space = MutableStateFlow(Storage())
    private val unshelved = MutableStateFlow(emptyList<Item>())
    override val asked: StateFlow<List<Item>> = unshelved.asStateFlow()
    override val storage: StateFlow<Storage> = space.asStateFlow()

    /** Two songs often share one. */
    val covers = Mutex()
    private val pace = Pace(now)

    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val turns = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    // Only for the coroutine that decides.
    private lateinit var children: CoroutineScope
    private var rows = emptyMap<ItemId, Row>()
    private var groups = emptyMap<ItemId, List<ItemId>>()
    /** An unreadable album or a request that could not be written. Null item for a user list. */
    private val unopened = LinkedHashMap<ItemId, Pair<Item?, Problem>>()
    private val opening = LinkedHashMap<ItemId, Pair<Item, Job>>()
    private var preferences = Preferences()
    private var otherBytes = 0L
    /** While it runs, nothing new starts: a server just asked for fewer requests. */
    private var rest: Job? = null

    // Started below: what it runs asks for `owner` itself.
    private val owner: Job =
        scope.launch(start = CoroutineStart.LAZY) {
            supervisorScope {
                children = this
                restore()
                launch {
                    // Both transfers share the same four updates per second.
                    for (update in updates) {
                        delay(250)
                        inTurn {
                            for (row in rows.values) if (row.job != null) row.shown = row.bytes
                            publish()
                        }
                    }
                }
                launch { network.connection.collect { inTurn { settle() } } }
                launch {
                    database.watch("setting") { preferences() }.collect { inTurn { obey(it) } }
                }
                launch {
                    database.groupChanges().collect {
                        inTurn { if (groups.isNotEmpty()) rewrite {} }
                    }
                }
                for (turn in turns) quietly { turn() }
            }
        }

    init {
        owner.start()
    }

    override fun start(item: Item) = later { ask(item) }

    private suspend fun ask(item: Item) =
        if (item.kind in groupKinds) openGroup(item)
        else rewrite(item.id, item) { want(null, listOf(item), now()) }

    private suspend fun openGroup(item: Item) {
        if (opening[item.id]?.second?.isActive == true) return
        val isHere = database.use { known(item) } in groups
        // Asked again: how it went before says nothing any more.
        opening -= item.id
        unopened -= item.id
        if (isHere) return publish()
        opening[item.id] =
            item to
                children.launch {
                    val job = coroutineContext.job
                    val inside = contents(item, online, library::whole)
                    inTurn {
                        if (opening[item.id]?.second !== job) return@inTurn
                        opening.remove(item.id)
                        when {
                            inside is Answer.Failed -> unopened[item.id] = item to inside.problem
                            inside is Answer.Ok && inside.value.isEmpty() ->
                                unopened[item.id] = item to Problem.NOT_FOUND
                            inside is Answer.Ok ->
                                return@inTurn rewrite(item.id, item) {
                                    want(item, inside.value, now())
                                }
                        }
                        publish()
                    }
                }
        publish()
    }

    /** The player found a missing or truncated file. Recheck in case it was replaced meanwhile. */
    fun missing(id: ItemId) = later {
        val row = rows[id] ?: return@later
        if (
            row.status == DownloadStatus.DONE && row.parts.any { files.size(it.name) != it.total }
        ) {
            row.measure(files)
            wake(listOf(row))
            settle()
        }
    }

    override fun startList(list: ItemId) = later { wantList(list) }

    private suspend fun wantList(list: ItemId) =
        rewrite(list) {
            if (listsQueries.listUniverse(list.value).executeAsOneOrNull() != null)
                downloadsQueries.addGroup(list.value)
        }

    override fun pause(ids: Set<ItemId>) = later {
        for (id in ids) opening[id]?.second?.cancel()
        val paused =
            rowsOf(ids).filter {
                it.status != DownloadStatus.DONE && it.status != DownloadStatus.FAILED
            }
        stop(paused)
        mark(paused, DownloadStatus.PAUSED)
        settle()
    }

    override fun resume(ids: Set<ItemId>) = later {
        wake(
            rowsOf(ids).filter {
                it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED
            },
        )
        retryUnopened(ids)
        settle()
    }

    private suspend fun retryUnopened(ids: Set<ItemId>) {
        for (id in ids) {
            opening[id]?.let { (item) -> openGroup(item) }
            unopened[id]?.let { (item) -> if (item != null) ask(item) else wantList(id) }
        }
    }

    override suspend fun remove(ids: Set<ItemId>) = inTurn {
        for (id in ids) opening.remove(id)?.second?.cancel()
        unopened -= ids
        rewrite { release(ids) }
    }

    private fun later(block: suspend () -> Unit) {
        turns.trySend(block)
    }

    /** After what was asked before. Never done when the one who asked was stopped meanwhile. */
    private suspend fun <T> inTurn(block: suspend () -> T): T {
        val answer = CompletableDeferred<Result<T>>(currentCoroutineContext().job)
        try {
            later { if (answer.isActive) answer.complete(runCatching { block() }) }
            return select {
                answer.onAwait { it }
                owner.onJoin { throw CancellationException("The engine has stopped") }
            }
                .getOrThrow()
        } finally {
            answer.cancel()
        }
    }

    /** Nothing is deleted before the database answered. */
    private suspend fun restore() {
        preferences = database.use { preferences() }
        val sizes = files.list()
        val stored =
            unlessFull {
                database.use {
                    follow(now())
                    stored()
                }
            } ?: database.use { stored() }
        groups = stored.groups
        rows = stored.rows
        mark(rows.values.filter { it.restore(sizes) }, DownloadStatus.WAITING)
        clean(sizes)
        settle()
    }

    /** Changes who wants what, then follows the tables: who came, who left. */
    private suspend fun rewrite(
        id: ItemId? = null,
        asked: Item? = null,
        change: Tables.() -> Unit,
    ) {
        val stored = unlessFull {
            database.use {
                change()
                follow(now())
                stored(rows)
            }
        }
        if (stored == null) {
            if (id != null && id !in rows && id !in groups) unopened[id] = asked to Problem.NO_SPACE
            publish()
            return
        }
        if (id != null) unopened -= id
        groups = stored.groups
        val gone = rows.values.filter { it.id !in stored.rows }
        // Without rows, their files belong to nobody: a crash from here on leaves nothing behind.
        stop(gone)
        rows = stored.rows
        if (gone.isNotEmpty()) clean(files.list())
        settle()
    }

    private suspend fun obey(wanted: Preferences) {
        val before = preferences.downloadLimitBytes ?: Long.MAX_VALUE
        val after = wanted.downloadLimitBytes ?: Long.MAX_VALUE
        preferences = wanted
        if (after > before) {
            wake(
                rows.values.filter {
                    it.status == DownloadStatus.PAUSED && it.problem == Problem.NO_SPACE
                },
            )
            retryUnopened(unopened.filterValues { it.second == Problem.NO_SPACE }.keys)
        } else if (after < before && room(Long.MAX_VALUE) < 0) noSpace()
        settle()
    }

    /** Starts and stops what the network and the two places allow, then says how things are. */
    private suspend fun settle() {
        if (!allowed()) {
            // A network change must not shorten a server's cooldown or refund an earlier try.
            val stopped = rows.values.filter { it.job != null }
            stop(stopped)
            mark(stopped, DownloadStatus.WAITING)
        } else if (rest == null) {
            val places = AT_ONCE - rows.values.count { it.job != null }
            val next =
                rows.values
                    .asSequence()
                    .filter { it.status == DownloadStatus.WAITING && it.retry == null }
                    .take(places)
                    .toList()
            if (!mark(next, DownloadStatus.RUNNING)) noSpace()
            else
                for (row in next) {
                    row.job = children.launch {
                        val failure = ItemTransfer(this@LocalDownloads, row).run()
                        inTurn { ended(row, failure) }
                    }
                }
        }
        publish()
    }

    private suspend fun ended(row: Row, failure: DownloadFailed?) {
        row.job = null
        row.booked = null
        if (failure != null) row.measure(files) else row.shown = row.bytes
        val problem = failure?.problem
        when {
            problem == null ->
                // Not written, it would not be true after a restart.
                if (!mark(listOf(row), DownloadStatus.DONE)) noSpace(row)
            problem == Problem.NO_SPACE -> noSpace(row)
            // The network went first: not a try.
            !allowed() -> mark(listOf(row), DownloadStatus.WAITING)
            problem == Problem.TOO_MANY_REQUESTS -> {
                retry(row, maxOf(BUSY_MS, failure.retryMs ?: 0))
                // The next ones are often on the same server.
                rest?.cancel()
                rest = children.launch {
                    delay(BUSY_MS)
                    inTurn {
                        rest = null
                        settle()
                    }
                }
            }
            failure.final || ++row.tries > waits.size ->
                // The device is not offline here: only the other side is.
                mark(
                    listOf(row),
                    DownloadStatus.FAILED,
                    if (problem == Problem.OFFLINE) Problem.UNAVAILABLE else problem,
                )
            else -> retry(row, waits[row.tries - 1])
        }
        settle()
    }

    private suspend fun retry(row: Row, waitMs: Long) {
        mark(listOf(row), DownloadStatus.WAITING)
        row.retry = children.launch {
            delay(waitMs)
            inTurn {
                row.retry = null
                settle()
            }
        }
    }

    private suspend fun wake(asleep: List<Row>) {
        for (row in asleep) row.tries = 0
        mark(asleep, DownloadStatus.WAITING)
    }

    /** [full] did not fit. Those waiting would only find the same. */
    private suspend fun noSpace(full: Row? = null) {
        val paused =
            rows.values.filter {
                it === full ||
                    it.status == DownloadStatus.WAITING ||
                    it.status == DownloadStatus.RUNNING && full == null
            }
        stop(paused)
        mark(paused, DownloadStatus.PAUSED, Problem.NO_SPACE)
    }

    /** Returns once they no longer touch a file. */
    private suspend fun stop(stopped: List<Row>) {
        for (row in stopped) {
            row.retry?.cancel()
            row.retry = null
            row.job?.cancel()
        }
        for (row in stopped) {
            row.job?.join() ?: continue
            row.job = null
            row.booked?.first?.takeIf(::isCover)?.let { quietly { files.delete(it) } }
            row.booked = null
            row.measure(files)
        }
    }

    private fun rowsOf(ids: Set<ItemId>): List<Row> =
        (ids + ids.flatMap { groups[it].orEmpty() }).mapNotNull(rows::get)

    private fun allowed(): Boolean =
        when (network.connection.value) {
            Connection.NONE -> false
            Connection.METERED -> preferences.downloadOnMobileData
            Connection.FREE -> true
        }

    private suspend fun mark(marked: List<Row>, status: DownloadStatus, problem: Problem? = null) =
        database.mark(now, marked, status, problem)

    /** One sample per growing file, so a byte cannot be both written and reserved. */
    private fun room(free: Long, except: Row? = null): Long =
        roomLeft(rows.values, preferences.downloadLimitBytes, otherBytes, free, except)

    /** Only covers and leftovers are outside the per-item counts. */
    private suspend fun clean(sizes: Map<String, Long>) {
        val others = sizes.toMutableMap()
        for (row in rows.values) {
            row.booked?.let { others.remove(it.first) }
            for (part in row.parts) {
                if (row.status != DownloadStatus.DONE) others.remove(part.temporary)
                if (part.sha256 != null) others.remove(part.name)
            }
        }
        val covers = unlessFull { database.use { downloadsQueries.covers().executeAsList() } }
        if (covers != null)
            for (name in others.keys - covers.mapTo(HashSet(), ::coverName)) {
                quietly {
                    files.delete(name)
                    others.remove(name)
                }
            }
        otherBytes = others.values.sum()
    }

    private suspend fun publish() {
        val connection = network.connection.value
        val allowed = allowed()
        val before = current.value
        current.value =
            buildMap(rows.size + groups.size + unopened.size) {
                for ((id, request) in unopened) put(id, unopened(request.second))
                for ((id, request) in opening) put(id, opening(request.second.isActive))
                for ((id, row) in rows) put(id, row.download(connection, allowed, before[id]))
                for ((id, members) in groups) put(id, together(members, this))
            }
        val items = unopened.values.mapNotNull { it.first } + opening.values.map { it.first }
        unshelved.value = items.distinctBy { it.id }
        space.value = Storage(otherBytes + rows.values.sumOf { it.bytes }, files.freeBytes())
    }

    /** One that has its place waits too when a server asks for fewer requests meanwhile. */
    suspend fun awaitTurn() {
        do {
            pace.awaitTurn()
            val resting = inTurn { rest }
            resting?.join()
        } while (resting != null)
    }

    suspend fun item(row: Row): Item = database.use { items(listOf(row.id)).single() }

    fun progress() {
        updates.trySend(Unit)
    }

    /** The files to have, with what is already there of each. */
    suspend fun plan(row: Row, chosen: List<OpenedFile>, talk: List<Talk>): List<Part> = inTurn {
        val before = row.parts
        val parts = row.partsFor(chosen)
        if (parts != before || talk != row.talk) {
            // First, so that the bytes of another file never go with the new row.
            for (part in before - parts.toSet()) files.erase(part)
            database.use {
                if (parts != before) writeParts(row, parts)
                writeTalk(row, talk)
            }
            row.parts = parts
            row.talk = talk
        }
        parts
    }

    /**
     * Lets the transfer of [row] write [name] up to [needed] bytes, or [wanted] when there is room.
     * Answers how far it may go, and throws when it is not far enough.
     */
    suspend fun book(row: Row, name: String, needed: Long, wanted: Long = needed): Long = inTurn {
        val left = room(files.freeBytes() - KEPT_FREE, row)
        val available = left + (row.parts.firstOrNull { it.temporary == name }?.bytes ?: 0)
        if (available < needed) throw DownloadFailed(Problem.NO_SPACE)
        minOf(wanted, available).also { row.booked = name to it }
    }

    suspend fun unbook(row: Row) = inTurn { row.booked = null }

    suspend fun keepCover(row: Row, name: String, size: Long) = inTurn {
        files.rename("$name.part", name)
        otherBytes += size
        row.booked = null
    }

    /** Written before the first byte it speaks about. */
    suspend fun describe(row: Row, part: Part, validator: String?, total: Long?) = inTurn {
        if (validator != part.validator || total != part.total)
            database.describe(row, part, validator, total, sha256 = null)
    }

    /** The file is whole. */
    suspend fun seal(row: Row, part: Part, size: Long, sha256: String) = inTurn {
        database.describe(row, part, part.validator, size, sha256)
        row.booked = null
    }

    /** The file is not what was written about it. */
    suspend fun forget(row: Row, part: Part) = inTurn {
        database.describe(row, part, null, null, null)
        files.erase(part)
    }
}
