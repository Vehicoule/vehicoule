package org.vehicoule.engine.playback

import kotlin.concurrent.Volatile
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
import org.vehicoule.engine.isDiskFull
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
 * session snapshots coalesce so only the newest one of each universe is written, and only the queue
 * rows that are new.
 */
internal class SessionStore(private val database: Database, private val scope: CoroutineScope) {
    private sealed interface Msg {
        data class Session(val snapshot: SessionSnapshot) : Msg

        data class Side(val write: SideWrite) : Msg

        data class Read(val universe: Universe, val queue: PlayQueue) : Msg

        data class Flush(val ack: CompletableDeferred<Unit>) : Msg
    }

    private val inbox = Channel<Msg>(Channel.UNLIMITED)

    /** As they are in the database. */
    private val written = HashMap<Universe, PlayQueue>()

    /** Newer than the database, which refused them. Tried again with each write. */
    @Volatile private var unwritten = emptyMap<Universe, SessionSnapshot>()

    /** What was heard while the disk was full. Nothing else would say it again. */
    private var unsaved = emptyList<SideWrite>()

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
    fun historyAtStart(universe: Universe): Deferred<Long> =
        scope.async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                database.use { historyGeneration(universe) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                -1L
            }
        }

    /** [queue] is as it is in the database, unless that one refused it. */
    fun markRead(universe: Universe, queue: PlayQueue) {
        inbox.trySend(Msg.Read(universe, queue))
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

    /** The queue used last, when the app starts. Throws when it cannot be read. */
    suspend fun loadLast(): LoadedSession? {
        val rows = database.read { sessionQueries.sessions().executeAsList() }
        repeats.update { newer ->
            rows.associate { universe(it.universe) to repeat(it.repeat) } + newer
        }
        return rows.find { it.present != 0L }?.let { load(universe(it.universe)) }
    }

    /** The queue of [universe] as it was left. Throws when it cannot be read. */
    suspend fun load(universe: Universe): LoadedSession? {
        flush()
        unwritten[universe]?.let {
            return loaded(universe, it.queue, it.positionMs, it.ended, it.durationMs, it.listen)
        }
        return database.read {
            val name = universe.name.lowercase()
            val row = sessionQueries.readSession(name).executeAsOneOrNull() ?: return@read null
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
            val queue = PlayQueue(entries, currentIdx, original, repeat)
            val ended = row.ended != 0L
            if (queue.currentEntry?.id?.value != row.entry_id)
                return@read loaded(universe, queue, 0L, ended, durationMs = null, listen = null)
            val listen =
                row.started_at_ms?.let {
                    Listen(
                        it,
                        CompletableDeferred(row.history_generation ?: -1L),
                        row.heard_ms ?: 0L,
                        row.recorded_ms,
                    )
                }
            loaded(universe, queue, row.position_ms, ended, row.duration_ms, listen)
        }
    }

    /** What was at its end starts again. */
    private fun loaded(
        universe: Universe,
        queue: PlayQueue,
        positionMs: Long,
        ended: Boolean,
        durationMs: Long?,
        listen: Listen?,
    ): LoadedSession {
        val duration = durationMs ?: queue.currentEntry?.item?.durationMs
        val position = positionMs.coerceAtLeast(0L)
        val restart = ended || (duration != null && duration > 0L && duration - position <= 3_000L)
        return LoadedSession(
            universe = universe,
            queue = queue,
            positionMs = if (restart) 0L else position,
            ended = ended,
            durationMs = duration,
            listen = listen.takeUnless { restart },
        )
    }

    /** Adds to a queue that is set aside. */
    suspend fun add(universe: Universe, added: List<Entry>, place: Place) {
        val kept = load(universe)
        val ended = kept?.ended == true
        submitSession(
            SessionSnapshot(
                universe = universe,
                present = false,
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
            database.read {
                val rows = sessionQueries.listEntries(listId.value).executeAsList()
                if (rows.isEmpty()) return@read null
                val itemMap = items(rows.map { ItemId(it.item_id) }).associateBy { it.id.value }
                val resolved = rows.mapNotNull { r -> itemMap[r.item_id]?.let { r.id to it } }
                if (resolved.isEmpty()) return@read null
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
        val sides = unsaved.toMutableList()
        unsaved = emptyList()
        val flushes = mutableListOf<CompletableDeferred<Unit>>()

        fun absorb(msg: Msg) {
            when (msg) {
                is Msg.Session -> {
                    sessions.remove(msg.snapshot.universe)
                    sessions[msg.snapshot.universe] = msg.snapshot
                }
                is Msg.Side -> sides += msg.write
                is Msg.Read -> if (msg.universe !in unwritten) written[msg.universe] = msg.queue
                is Msg.Flush -> flushes += msg.ack
            }
        }

        absorb(first)
        while (true) {
            val next = inbox.tryReceive().getOrNull() ?: break
            absorb(next)
        }

        var left = emptyList<SessionSnapshot>()
        suspend fun tryNow(now: List<SessionSnapshot>, sides: List<SideWrite> = emptyList()) {
            if (now.isEmpty() && sides.isEmpty()) return
            if (!write(now, sides)) left = left + now
            // The one used last is written: those before it no longer are.
            else if (now.any { it.present }) left = left.map { it.copy(present = false) }
        }
        // First, and each on its own: what comes now is newer, and must not fail with them.
        for (old in unwritten.values) if (old.universe !in sessions) tryNow(listOf(old))
        tryNow(sessions.values.toList(), sides)
        unwritten = left.associateBy { it.universe }
        for (ack in flushes) ack.complete(Unit)
    }

    /** False when the database refused: the player keeps working without it. */
    private suspend fun write(sessions: List<SessionSnapshot>, sides: List<SideWrite>): Boolean {
        try {
            val listens =
                sessions.mapNotNull { it.listen } +
                    sides.filterIsInstance<SideWrite.Play>().map { it.listen }
            val generations = listens.associate { it.generation to it.generation.await() }
            database.use {
                val kept = HashMap<Item, ItemId>()
                fun keptId(item: Item): ItemId = kept.getOrPut(item) { keep(item) }

                for (session in sessions) {
                    writeQueue(session, ::keptId)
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
                                side.item.universe,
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
            sessions.forEach { written[it.universe] = it.queue }
            return true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e.isDiskFull()) unsaved += sides
            return false
        }
    }

    private fun Tables.writeQueue(snapshot: SessionSnapshot, keptId: (Item) -> ItemId) {
        val universe = snapshot.universe.name.lowercase()
        val entries = snapshot.queue.entries
        val before = written[snapshot.universe]?.takeIf(snapshot.queue::continues)?.entries?.size
        if (before == null) sessionQueries.clearQueue(universe)
        else if (before == entries.size) return
        val origIndex = snapshot.queue.original?.withIndex()?.associate { it.value.id to it.index }
        for (idx in (before ?: 0)..entries.lastIndex) {
            val entry = entries[idx]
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
