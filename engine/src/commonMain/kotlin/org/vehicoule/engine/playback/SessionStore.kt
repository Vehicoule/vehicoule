package org.vehicoule.engine.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.historyGeneration
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

internal data class LoadedSession(
    val universe: Universe,
    val queue: PlayQueue,
    val positionMs: Long,
    val ended: Boolean,
    val durationMs: Long?,
    val listen: Listen?,
) {
    val status: Status
        get() =
            if (queue.entries.isEmpty()) Status.STOPPED
            else if (ended) Status.ENDED else Status.PAUSED
}

internal data class SessionSnapshot(
    val universe: Universe,
    /** Else it is set aside. */
    val present: Boolean,
    val queueVersion: Long,
    val queue: PlayQueue,
    val positionMs: Long,
    val ended: Boolean,
    val durationMs: Long?,
    val listen: Listen?,
)

internal sealed interface SideWrite {
    data class Play(val item: Item, val listen: Listen, val playedMs: Long) : SideWrite

    data class Progress(
        val item: Item,
        val positionMs: Long,
        val fraction: Double,
        val updatedAtMs: Long,
    ) : SideWrite

    data class Finished(val item: Item, val finishedAtMs: Long) : SideWrite
}

/**
 * Loads and writes the playback session, plays and item progress off the caller's thread. Pending
 * session snapshots coalesce so only the newest one of each universe is written, and queue rows are
 * written only when the queue version changes.
 */
internal class SessionStore(private val database: Database, private val scope: CoroutineScope) {
    private sealed interface Msg {
        data class Session(val snapshot: SessionSnapshot) : Msg

        data class Side(val write: SideWrite) : Msg

        data class MarkPersisted(val universe: Universe, val version: Long) : Msg

        data class Flush(val ack: CompletableDeferred<Unit>) : Msg
    }

    private val inbox = Channel<Msg>(Channel.UNLIMITED)
    /** There may be a queue, but it could not be read: only a new one may replace it. */
    var unread = false
        private set

    private val lastWrittenQueueVersions = HashMap<Universe, Long>()

    /** Here rather than read again, so that playing never waits for the database. */
    private val repeats = MutableStateFlow(emptyMap<Universe, Repeat>())

    init {
        scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val first = inbox.receiveCatching().getOrNull() ?: break
                    processBatch(first)
                }
            } finally {
                inbox.close()
                while (true) {
                    val leftover = inbox.tryReceive().getOrNull() ?: break
                    if (leftover is Msg.Flush) leftover.ack.complete(Unit)
                }
            }
        }
    }

    // Queue this read with clears immediately, without blocking the player on the database.
    fun historyAtStart(): Deferred<Long> =
        scope.async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                database.use { historyGeneration() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                -1L
            }
        }

    fun markQueuePersisted(universe: Universe, version: Long) {
        inbox.trySend(Msg.MarkPersisted(universe, version))
    }

    fun submitSession(snapshot: SessionSnapshot) {
        repeats.update { it + (snapshot.universe to snapshot.queue.repeat) }
        inbox.trySend(Msg.Session(snapshot))
    }

    fun submitSide(write: SideWrite) {
        inbox.trySend(Msg.Side(write))
    }

    suspend fun flush() {
        val ack = CompletableDeferred<Unit>()
        if (inbox.trySend(Msg.Flush(ack)).isSuccess) {
            ack.await()
        }
    }

    /** The queue used last, when the app starts. */
    suspend fun loadLast(): LoadedSession? =
        try {
            val rows = database.use { sessionQueries.sessions().executeAsList() }
            repeats.update { newer ->
                rows.associate { universe(it.universe) to repeat(it.repeat) } + newer
            }
            rows.find { it.present != 0L }?.let { load(universe(it.universe)) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            unread = true
            null
        }

    /** The queue of [universe] as it was left. Throws when it cannot be read. */
    suspend fun load(universe: Universe): LoadedSession? {
        flush()
        return database.use {
            val name = universe.name.lowercase()
            val row = sessionQueries.readSession(name).executeAsOneOrNull() ?: return@use null
            val queueRows = sessionQueries.readQueue(name).executeAsList()

            val itemMap = items(queueRows.map { ItemId(it.item_id) }).associateBy { it.id.value }
            val entries = queueRows.mapNotNull { q ->
                itemMap[q.item_id]?.let { Entry(EntryId(q.id), it) }
            }

            val shuffled = row.shuffled != 0L
            val original =
                if (!shuffled) null
                else {
                    val byId = entries.associateBy { it.id.value }
                    queueRows.sortedBy { it.original_position }.mapNotNull { byId[it.id] }
                }
            val repeat = repeat(row.repeat)
            val currentIdx =
                if (entries.isEmpty()) -1
                else entries.indexOfFirst { it.id.value == row.entry_id }.coerceAtLeast(0)
            val ended = row.ended != 0L
            val current = entries.getOrNull(currentIdx)
            val sameEntry = current != null && current.id.value == row.entry_id
            val duration = row.duration_ms?.takeIf { sameEntry } ?: current?.item?.durationMs
            val rawPos = row.position_ms.coerceAtLeast(0L)
            val restart =
                ended ||
                    !sameEntry ||
                    (duration != null && duration > 0L && duration - rawPos <= 3_000L)
            val listen =
                if (restart) null
                else
                    row.started_at_ms?.let {
                        Listen(
                            it,
                            CompletableDeferred(row.history_generation ?: -1L),
                            row.heard_ms ?: 0L,
                            row.recorded_ms,
                        )
                    }
            LoadedSession(
                universe = universe,
                queue = PlayQueue(entries, currentIdx, original, repeat),
                positionMs = if (restart) 0L else rawPos,
                durationMs = duration,
                listen = listen,
                ended = ended,
            )
        }
    }

    /** Adds to a queue that is set aside. */
    suspend fun add(universe: Universe, queueVersion: Long, added: List<Entry>, place: Place) {
        val kept = load(universe)
        val ended = kept?.ended == true
        submitSession(
            SessionSnapshot(
                universe = universe,
                present = false,
                queueVersion = queueVersion,
                queue = (kept?.queue ?: PlayQueue()).add(added, place, ended),
                positionMs = kept?.positionMs ?: 0L,
                ended = false,
                durationMs = kept?.durationMs.takeUnless { ended },
                listen = kept?.listen,
            ),
        )
    }

    /** What the next queue of [universe] starts with. */
    fun repeatOf(universe: Universe): Repeat = repeats.value[universe] ?: Repeat.OFF

    private fun universe(name: String) = Universe.valueOf(name.uppercase())

    private fun repeat(name: String) =
        Repeat.entries.find { it.name.equals(name, ignoreCase = true) } ?: Repeat.OFF

    suspend fun loadList(listId: ItemId, startAt: EntryId?): Pair<List<Item>, Int?>? =
        try {
            database.use {
                val rows = sessionQueries.listEntries(listId.value).executeAsList()
                if (rows.isEmpty()) return@use null
                val itemMap = items(rows.map { ItemId(it.item_id) }).associateBy { it.id.value }
                val resolved = rows.mapNotNull { r -> itemMap[r.item_id]?.let { r.id to it } }
                if (resolved.isEmpty()) return@use null
                val startIdx = startAt?.let { wanted ->
                    resolved.indexOfFirst { it.first == wanted.value }.takeIf { it >= 0 }
                }
                resolved.map { it.second } to startIdx
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }

    private suspend fun processBatch(first: Msg) {
        // In the order they were used.
        val sessions = LinkedHashMap<Universe, SessionSnapshot>()
        val sides = mutableListOf<SideWrite>()
        val flushes = mutableListOf<CompletableDeferred<Unit>>()

        fun absorb(msg: Msg) {
            when (msg) {
                is Msg.Session -> {
                    sessions.remove(msg.snapshot.universe)
                    sessions[msg.snapshot.universe] = msg.snapshot
                }
                is Msg.Side -> sides += msg.write
                is Msg.MarkPersisted -> lastWrittenQueueVersions[msg.universe] = msg.version
                is Msg.Flush -> flushes += msg.ack
            }
        }

        absorb(first)
        while (true) {
            val next = inbox.tryReceive().getOrNull() ?: break
            absorb(next)
        }

        if (sessions.isNotEmpty() || sides.isNotEmpty()) write(sessions.values.toList(), sides)
        for (ack in flushes) ack.complete(Unit)
    }

    private suspend fun write(sessions: List<SessionSnapshot>, sides: List<SideWrite>) {
        try {
            val listens =
                sessions.mapNotNull { it.listen } +
                    sides.filterIsInstance<SideWrite.Play>().map { it.listen }
            val generations = listens.associate { it.generation to it.generation.await() }
            val changed = sessions.filter {
                it.queueVersion != lastWrittenQueueVersions[it.universe]
            }
            database.use {
                val kept = HashMap<Item, ItemId>()
                fun keptId(item: Item): ItemId = kept.getOrPut(item) { keep(item) }

                for (session in changed) writeQueue(session, ::keptId)
                for (session in sessions) {
                    writeSession(session, session.listen?.let { generations[it.generation] })
                }

                for (side in sides) {
                    when (side) {
                        is SideWrite.Play -> {
                            val id = keptId(side.item)
                            recordPlay(
                                id,
                                side.listen.startedAtMs,
                                side.playedMs,
                                generations.getValue(side.listen.generation),
                            )
                        }
                        is SideWrite.Progress -> {
                            val id = keptId(side.item)
                            sessionQueries.saveProgress(
                                itemId = id.value,
                                positionMs = side.positionMs,
                                fraction = side.fraction,
                                updatedAtMs = side.updatedAtMs,
                            )
                        }
                        is SideWrite.Finished -> {
                            val id = keptId(side.item)
                            sessionQueries.markFinished(id.value, side.finishedAtMs)
                            sessionQueries.saveProgress(
                                itemId = id.value,
                                positionMs = 0L,
                                fraction = 0.0,
                                updatedAtMs = side.finishedAtMs,
                            )
                        }
                    }
                }
            }
            changed.forEach { lastWrittenQueueVersions[it.universe] = it.queueVersion }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Drop failed DB writes so the player keeps working even with a broken database.
        }
    }

    private fun Tables.writeQueue(snapshot: SessionSnapshot, keptId: (Item) -> ItemId) {
        val universe = snapshot.universe.name.lowercase()
        sessionQueries.clearQueue(universe)
        val origIndex = snapshot.queue.original?.withIndex()?.associate { it.value.id to it.index }
        snapshot.queue.entries.forEachIndexed { idx, entry ->
            sessionQueries.putQueueEntry(
                id = entry.id.value,
                universe = universe,
                itemId = keptId(entry.item).value,
                position = idx.toLong(),
                originalPosition = (origIndex?.get(entry.id) ?: idx).toLong(),
            )
        }
    }

    private fun Tables.writeSession(snapshot: SessionSnapshot, generation: Long?) {
        val universe = snapshot.universe.name.lowercase()
        sessionQueries.saveSession(
            universe = universe,
            entryId = snapshot.queue.currentEntry?.id?.value,
            positionMs = snapshot.positionMs,
            ended = if (snapshot.ended) 1L else 0L,
            shuffled = if (snapshot.queue.shuffled) 1L else 0L,
            repeat = snapshot.queue.repeat.name.lowercase(),
            durationMs = snapshot.durationMs,
            startedAtMs = snapshot.listen?.startedAtMs,
            heardMs = snapshot.listen?.heardMs,
            recordedMs = snapshot.listen?.recordedMs,
            historyGeneration = generation,
        )
        if (snapshot.present) sessionQueries.usedLast(universe)
    }
}
