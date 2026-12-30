package org.vehicoule.engine.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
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
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Storage
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.Network
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.backup.preferences
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.known
import org.vehicoule.engine.online.PluginOpener
import org.vehicoule.engine.plugins.OpenedFile

/**
 * One coroutine decides, one thing at a time, and alone touches the rows. An [ItemTransfer] only
 * moves bytes and asks it for the rest. When it stops one, it waits for the end of it before going
 * on.
 */
internal class LocalDownloads(
    private val database: Database,
    val files: OwnFiles,
    private val network: Network,
    private val library: Library,
    val online: Online,
    val opener: PluginOpener,
    scope: CoroutineScope,
    private val now: () -> Long,
) : Downloads {
    private val current = MutableStateFlow(emptyMap<ItemId, Download>())
    override val states: StateFlow<Map<ItemId, Download>> = current.asStateFlow()
    private val space = MutableStateFlow(Storage())
    override val storage: StateFlow<Storage> = space.asStateFlow()

    /** Two songs often share one. */
    val covers = Mutex()

    private val turns = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    // Only for the coroutine that decides.
    private lateinit var children: CoroutineScope
    private val rows = LinkedHashMap<ItemId, Row>()
    private var groups = emptyMap<ItemId, List<ItemId>>()
    /** What could not even get a row, an album nobody could read. Forgotten with the app. */
    private val unopened = LinkedHashMap<ItemId, Pair<Item, Problem>>()
    private var preferences = Preferences()
    private var used = 0L

    private val owner: Job = scope.launch {
        supervisorScope {
            children = this
            restore()
            launch { network.connection.collect { inTurn { settle() } } }
            launch {
                database.watch("setting") { preferences() }.collect { inTurn { obey(it) } }
            }
            launch {
                var change = 0
                database
                    .watch("user_list", "user_list_entry", "merged") { ++change }
                    .collect {
                        inTurn {
                            val _ = unlessFull { rewrite {} }
                        }
                    }
            }
            for (turn in turns) turn()
        }
    }

    // What the user asks ----------------------------------------------------------------------

    override suspend fun start(item: Item) {
        if (item.kind !in groupKinds) return inTurn { take(item, null, listOf(item)) }
        if (inTurn { database.use { known(item) } in groups }) return
        val inside = contents(item, library, online)
        inTurn {
            when {
                inside is Answer.Failed -> unopened[item.id] = item to inside.problem
                inside is Answer.Ok && inside.value.isEmpty() ->
                    unopened[item.id] = item to Problem.NOT_FOUND
                inside is Answer.Ok -> take(item, item, inside.value)
            }
            publish()
        }
    }

    private suspend fun take(asked: Item, group: Item?, items: List<Item>) {
        unopened -= asked.id
        if (unlessFull { rewrite { want(group, items, now()) } } == null) {
            unopened[asked.id] = asked to Problem.NO_SPACE
            publish()
        }
    }

    override suspend fun startList(list: ItemId) = inTurn {
        rewrite {
            if (listsQueries.listUniverse(list.value).executeAsOneOrNull() != null)
                downloadsQueries.addGroup(list.value)
        }
    }

    override fun pause(ids: Set<ItemId>) = later {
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
        for (id in ids) unopened.remove(id)?.let { (item) -> children.launch { start(item) } }
        settle()
    }

    override suspend fun remove(ids: Set<ItemId>) = inTurn {
        unopened -= ids
        rewrite { release(ids) }
    }

    // One thing at a time ---------------------------------------------------------------------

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
        val broken = ArrayList<Row>()
        for (row in stored.rows) {
            rows[row.id] = row
            val done = row.status == DownloadStatus.DONE
            for (part in row.parts) {
                val named = sizes[part.name]
                part.finished = done && named != null && named == part.total
                part.bytes =
                    if (part.finished) named ?: 0
                    else sizes[part.temporary] ?: named?.takeIf { part.sha256 != null } ?: 0
            }
            if (done && (row.parts.isEmpty() || row.parts.any { !it.finished })) broken += row
        }
        mark(broken, DownloadStatus.WAITING)
        clean()
        for (row in rows.values) row.shown = row.bytes
        settle()
    }

    /** Changes who wants what, then follows the tables: who came, who left. */
    private suspend fun rewrite(change: Tables.() -> Unit) {
        val stored = database.use {
            change()
            follow(now())
            stored()
        }
        groups = stored.groups
        val wanted = stored.rows.associateBy { it.id }
        val gone = rows.values.filter { it.id !in wanted }
        // Without rows, their files belong to nobody: a crash from here on leaves nothing behind.
        stop(gone)
        rows.keys.retainAll(wanted.keys)
        for ((id, row) in wanted) if (id !in rows) rows[id] = row
        if (gone.isNotEmpty()) clean()
        settle()
    }

    private suspend fun obey(wanted: Preferences) {
        val before = preferences.downloadLimitBytes ?: Long.MAX_VALUE
        val after = wanted.downloadLimitBytes ?: Long.MAX_VALUE
        preferences = wanted
        if (after > before)
            wake(
                rows.values.filter {
                    it.status == DownloadStatus.PAUSED && it.problem == Problem.NO_SPACE
                },
            )
        else if (after < before && rows.values.any { it.job != null }) {
            val sizes = measure()
            if (used + promised(sizes) > after) noSpace()
        }
        settle()
    }

    /** Starts and stops what the network and the two places allow, then says how things are. */
    private suspend fun settle() {
        if (!allowed()) {
            val stopped = rows.values.filter { it.job != null || it.retry != null }
            // Losing the network often breaks a transfer before the system says so.
            for (row in stopped) if (row.retry != null && row.tries > 0) row.tries--
            stop(stopped)
            mark(stopped, DownloadStatus.WAITING)
        } else {
            val places = AT_ONCE - rows.values.count { it.job != null }
            val next =
                rows.values
                    .filter { it.status == DownloadStatus.WAITING && it.retry == null }
                    .take(places)
            mark(next, DownloadStatus.RUNNING)
            for (row in next) {
                row.measured = row.bytes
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
        see(listOf(row))
        val problem = failure?.problem
        when {
            problem == null ->
                // Not written, it would not be true after a restart.
                if (!mark(listOf(row), DownloadStatus.DONE)) noSpace(row)
            problem == Problem.NO_SPACE -> noSpace(row)
            // The network went first: not a try.
            !allowed() -> mark(listOf(row), DownloadStatus.WAITING)
            problem == Problem.TOO_MANY_REQUESTS -> retry(row, BUSY_MS)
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
        val running = stopped.filter { it.job != null }
        for (row in stopped) {
            row.retry?.cancel()
            row.retry = null
            row.job?.cancel()
        }
        if (running.isEmpty()) return
        for (row in running) {
            row.job?.join()
            row.job = null
            row.booked?.first?.takeIf(::isCover)?.let { quietly { files.delete(it) } }
            row.booked = null
        }
        see(running)
    }

    private fun rowsOf(ids: Set<ItemId>): List<Row> =
        (ids + ids.flatMap { groups[it].orEmpty() }).mapNotNull(rows::get)

    private fun allowed(): Boolean =
        when (network.connection.value) {
            Connection.NONE -> false
            Connection.METERED -> preferences.downloadOnMobileData
            Connection.FREE -> true
        }

    // Rows and files --------------------------------------------------------------------------

    /** False when the disk is so full that it could not be written: then only the memory knows. */
    private suspend fun mark(
        marked: List<Row>,
        status: DownloadStatus,
        problem: Problem? = null,
    ): Boolean {
        val changed = marked.filter { it.status != status || it.problem != problem }
        if (changed.isEmpty()) return true
        for (row in changed) {
            row.status = status
            row.problem = problem
        }
        return unlessFull {
            database.use {
                for (row in changed) downloadsQueries.mark(
                    status.name.lowercase(),
                    problem?.name?.lowercase(),
                    now(),
                    row.id.value,
                )
            }
        } != null
    }

    /** What is in the folder now. */
    private suspend fun measure(): Map<String, Long> {
        val sizes = files.list()
        used = sizes.values.sum()
        for (row in rows.values) if (row.job != null) row.measured = row.bytes
        return sizes
    }

    /** After a transfer: a write may have reached the disk without its answer. */
    private suspend fun see(stopped: List<Row>) {
        val sizes = measure()
        for (row in stopped) {
            for (part in row.parts) part.bytes =
                (if (part.finished) sizes[part.name] else sizes[part.temporary])
                    ?: sizes[part.name]?.takeIf { part.sha256 != null }
                    ?: 0
            row.shown = row.bytes
        }
    }

    /** What the running ones may still add. */
    private fun promised(sizes: Map<String, Long>, except: Row? = null): Long =
        rows.values
            .filter { it !== except && it.job != null }
            .mapNotNull { it.booked }
            .sumOf { (name, size) -> (size - (sizes[name] ?: 0)).coerceAtLeast(0) }

    /** Only what nobody knows. */
    private suspend fun clean() {
        val known = HashSet<String>()
        for (row in rows.values) {
            row.booked?.let { known += it.first }
            for (part in row.parts) {
                if (row.status != DownloadStatus.DONE) known += part.temporary
                if (part.sha256 != null) known += part.name
            }
        }
        known += database.use { downloadsQueries.covers().executeAsList() }.map(::coverName)
        for (name in files.list().keys - known) quietly { files.delete(name) }
        measure()
    }

    private suspend fun publish() {
        val connection = network.connection.value
        val allowed = allowed()
        val items = rows.mapValues { (_, row) ->
            row.download(connection, allowed)
        }
        val grown = rows.values.filter { it.job != null }.sumOf { it.bytes - it.measured }
        space.value = Storage(used + grown, files.freeBytes())
        current.value =
            unopened.mapValues { (_, why) ->
                val full = why.second == Problem.NO_SPACE
                Download(
                    if (full) DownloadStatus.PAUSED else DownloadStatus.FAILED,
                    problem = why.second,
                )
            } +
                items +
                groups.mapValues { (_, members) -> together(members.mapNotNull(items::get)) }
    }

    // What a transfer asks --------------------------------------------------------------------

    suspend fun item(row: Row): Item = database.use { items(listOf(row.id)).single() }

    suspend fun show(row: Row) = inTurn {
        row.shown = row.bytes
        publish()
    }

    /** The files to have, with what is already there of each. */
    suspend fun plan(row: Row, chosen: List<OpenedFile>): List<Part> = inTurn {
        val before = row.parts
        val parts = row.partsFor(chosen)
        if (parts != before) {
            // First, so that the bytes of another file never go with the new row.
            for (part in before - parts.toSet()) files.erase(part)
            database.use { writeParts(row, parts) }
            row.parts = parts
        }
        parts
    }

    /**
     * Lets the transfer of [row] write [name] up to [needed] bytes, or [wanted] when there is room.
     * Answers how far it may go, and throws when it is not far enough.
     */
    suspend fun book(row: Row, name: String, needed: Long, wanted: Long = needed): Long = inTurn {
        val sizes = measure()
        val limit = preferences.downloadLimitBytes ?: Long.MAX_VALUE
        val left = minOf(limit - used, files.freeBytes() - KEPT_FREE)
        val room = left - promised(sizes, except = row) + (sizes[name] ?: 0)
        if (room < needed) throw DownloadFailed(Problem.NO_SPACE)
        minOf(wanted, room).also { row.booked = name to it }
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

    private companion object {
        const val AT_ONCE = 2
        const val KEPT_FREE = 200_000_000L
        /** Between two asks of a plugin or a server that wants fewer. */
        const val BUSY_MS = 30_000L
        /** After each try but the fifth. */
        val waits = listOf(2_000L, 8_000L, 30_000L, 120_000L)
    }
}
