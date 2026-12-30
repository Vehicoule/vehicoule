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
import kotlinx.coroutines.launch
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Repeat
import org.vehicoule.engine.Database
import org.vehicoule.engine.historyGeneration
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

internal data class LoadedSession(
    val queue: PlayQueue,
    val positionMs: Long,
    val ended: Boolean,
    val durationMs: Long?,
    val listen: Listen?,
)

internal data class SessionSnapshot(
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
 * session snapshots coalesce so only the newest one is written, and queue rows are written only
 * when the queue version changes.
 */
internal class SessionStore(private val database: Database, private val scope: CoroutineScope) {
    private sealed interface Msg {
        data class Session(val snapshot: SessionSnapshot) : Msg

        data class Side(val write: SideWrite) : Msg

        data class MarkPersisted(val version: Long) : Msg

        data class Flush(val ack: CompletableDeferred<Unit>) : Msg
    }

    private val inbox = Channel<Msg>(Channel.UNLIMITED)
    /** There may be a queue, but it could not be read: only a new one may replace it. */
    var unread = false
        private set

    private var lastWrittenQueueVersion: Long = -1L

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

    fun markQueuePersisted(version: Long) {
        inbox.trySend(Msg.MarkPersisted(version))
    }

    fun submitSession(snapshot: SessionSnapshot) {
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

    suspend fun load(): LoadedSession? =
        try {
            database.use {
                val row = sessionQueries.readSession().executeAsOneOrNull() ?: return@use null
                val queueRows = sessionQueries.readQueue().executeAsList()

                val itemMap =
                    items(queueRows.map { ItemId(it.item_id) }).associateBy { it.id.value }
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
                val repeat =
                    Repeat.entries.find { it.name.equals(row.repeat, ignoreCase = true) }
                        ?: Repeat.OFF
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
                    queue = PlayQueue(entries, currentIdx, original, repeat),
                    positionMs = if (restart) 0L else rawPos,
                    durationMs = duration,
                    listen = listen,
                    ended = ended,
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            unread = true
            null
        }

    suspend fun loadList(listId: ItemId, startAt: EntryId?): Pair<List<Item>, Int>? =
        try {
            database.use {
                val rows = sessionQueries.listEntries(listId.value).executeAsList()
                if (rows.isEmpty()) return@use null
                val itemMap = items(rows.map { ItemId(it.item_id) }).associateBy { it.id.value }
                val resolved = rows.mapNotNull { r -> itemMap[r.item_id]?.let { r.id to it } }
                if (resolved.isEmpty()) return@use null
                val startIdx =
                    startAt?.let { wanted ->
                        resolved.indexOfFirst { it.first == wanted.value }.takeIf { it >= 0 }
                    } ?: 0
                resolved.map { it.second } to startIdx
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }

    private suspend fun processBatch(first: Msg) {
        var latestSession: SessionSnapshot? = null
        val sides = mutableListOf<SideWrite>()
        val flushes = mutableListOf<CompletableDeferred<Unit>>()

        fun absorb(msg: Msg) {
            when (msg) {
                is Msg.Session -> latestSession = msg.snapshot
                is Msg.Side -> sides += msg.write
                is Msg.MarkPersisted -> lastWrittenQueueVersion = msg.version
                is Msg.Flush -> flushes += msg.ack
            }
        }

        absorb(first)
        while (true) {
            val next = inbox.tryReceive().getOrNull() ?: break
            absorb(next)
        }

        if (latestSession != null || sides.isNotEmpty()) {
            write(latestSession, sides)
        }
        for (ack in flushes) ack.complete(Unit)
    }

    private suspend fun write(snapshot: SessionSnapshot?, sides: List<SideWrite>) {
        try {
            val generation = snapshot?.listen?.generation?.await()
            val generations =
                sides.filterIsInstance<SideWrite.Play>().associate {
                    it.listen.generation to it.listen.generation.await()
                }
            val wroteQueue = snapshot != null && snapshot.queueVersion != lastWrittenQueueVersion
            database.use {
                val kept = HashMap<Item, ItemId>()
                fun keptId(item: Item): ItemId = kept.getOrPut(item) { keep(item) }

                if (snapshot != null) {
                    if (wroteQueue) {
                        sessionQueries.clearQueue()
                        val origIndex =
                            snapshot.queue.original?.withIndex()?.associate {
                                it.value.id to it.index
                            }
                        snapshot.queue.entries.forEachIndexed { idx, entry ->
                            val itemId = keptId(entry.item)
                            val origPos = origIndex?.get(entry.id) ?: idx
                            sessionQueries.putQueueEntry(
                                id = entry.id.value,
                                itemId = itemId.value,
                                position = idx.toLong(),
                                originalPosition = origPos.toLong(),
                            )
                        }
                    }
                    sessionQueries.saveSession(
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
            if (wroteQueue) {
                lastWrittenQueueVersion = snapshot.queueVersion
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Drop failed DB writes so the player keeps working even with a broken database.
        }
    }
}
