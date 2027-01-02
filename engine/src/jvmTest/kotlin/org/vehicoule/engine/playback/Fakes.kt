package org.vehicoule.engine.playback

import app.cash.sqldelight.db.QueryResult
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import org.vehicoule.api.Answer
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Parent
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.keep

internal sealed interface SoundCall {
    data class Load(val load: Long, val media: Media, val startMs: Long, val play: Boolean) :
        SoundCall

    data class Prepare(val load: Long, val media: Media?) : SoundCall

    data class Skip(val load: Long) : SoundCall

    data object Play : SoundCall

    data object Pause : SoundCall

    data class Seek(val seek: Long, val positionMs: Long) : SoundCall

    data object Stop : SoundCall
}

/**
 * Fake audio backend that records every call and lets tests emit arbitrary events, including late,
 * duplicated and out-of-order ones.
 */
internal class FakeSound(var autoStart: Boolean = false) : Sound {
    private val channel = Channel<SoundEvent>(Channel.UNLIMITED)
    private val _calls = MutableStateFlow<List<SoundCall>>(emptyList())

    override val events: Flow<SoundEvent> = channel.receiveAsFlow()
    override var isTaken = false

    val calls: StateFlow<List<SoundCall>> = _calls.asStateFlow()
    val loads: List<SoundCall.Load>
        get() = _calls.value.filterIsInstance<SoundCall.Load>()

    val prepares: List<SoundCall.Prepare>
        get() = _calls.value.filterIsInstance<SoundCall.Prepare>()

    val seeks: List<SoundCall.Seek>
        get() = _calls.value.filterIsInstance<SoundCall.Seek>()

    var onCall: ((SoundCall) -> Unit)? = null

    private var currentLoad: Long = 0
    private var currentSeek: Long = 0
    private var currentPos: Long = 0
    private var currentPlaying: Boolean = false

    fun emit(event: SoundEvent) {
        check(channel.trySend(event).isSuccess)
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        val call = SoundCall.Load(load, media, startMs, play)
        record(call)
        currentLoad = load
        currentSeek = 0
        currentPos = startMs
        currentPlaying = play
        if (autoStart) emit(SoundEvent.Moved(load, 0, startMs, play))
    }

    override fun prepare(load: Long, media: Media?) {
        record(SoundCall.Prepare(load, media))
    }

    override fun skip(load: Long) {
        record(SoundCall.Skip(load))
        currentLoad = load
        currentSeek = 0
        currentPos = 0
        currentPlaying = true
        if (autoStart) emit(SoundEvent.Moved(load, 0, 0, true))
    }

    override fun play() {
        record(SoundCall.Play)
        currentPlaying = true
        if (autoStart && currentLoad > 0) {
            emit(SoundEvent.Moved(currentLoad, currentSeek, currentPos, true))
        }
    }

    override fun pause() {
        record(SoundCall.Pause)
        currentPlaying = false
        if (autoStart && currentLoad > 0) {
            emit(SoundEvent.Moved(currentLoad, currentSeek, currentPos, false))
        }
    }

    override fun seek(seek: Long, positionMs: Long) {
        record(SoundCall.Seek(seek, positionMs))
        currentSeek = seek
        currentPos = positionMs
        if (autoStart && currentLoad > 0) {
            emit(SoundEvent.Moved(currentLoad, currentSeek, currentPos, currentPlaying))
        }
    }

    override fun stop() {
        record(SoundCall.Stop)
        currentPlaying = false
    }

    suspend fun awaitLoads(count: Int): List<SoundCall.Load> =
        _calls.map { it.filterIsInstance<SoundCall.Load>() }.first { it.size >= count }

    suspend fun awaitSkip(): SoundCall.Skip =
        _calls.map { it.filterIsInstance<SoundCall.Skip>() }.first { it.isNotEmpty() }.last()

    suspend fun awaitPrepares(count: Int): List<SoundCall.Prepare> =
        _calls.map { it.filterIsInstance<SoundCall.Prepare>() }.first { it.size >= count }

    suspend fun awaitSeeks(count: Int): List<SoundCall.Seek> =
        _calls.map { it.filterIsInstance<SoundCall.Seek>() }.first { it.size >= count }

    suspend fun awaitCall(predicate: (SoundCall) -> Boolean): SoundCall =
        _calls.first { it.any(predicate) }.last(predicate)

    private fun record(call: SoundCall) {
        _calls.update { it + call }
        onCall?.invoke(call)
    }
}

internal data class OpenCall(val item: ItemId, val fresh: Boolean)

internal class FakeOpener(
    var handler: suspend (ItemId, Boolean) -> Answer<Playable> = { id, _ ->
        Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
    },
) : Opener {
    private val _calls = MutableStateFlow<List<OpenCall>>(emptyList())
    private val _cancelled = MutableStateFlow<List<OpenCall>>(emptyList())

    val calls: StateFlow<List<OpenCall>> = _calls.asStateFlow()
    val cancelled: StateFlow<List<OpenCall>> = _cancelled.asStateFlow()

    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val call = OpenCall(item.id, fresh)
        _calls.update { it + call }
        return try {
            handler(item.id, fresh)
        } catch (e: CancellationException) {
            _cancelled.update { it + call }
            throw e
        }
    }

    suspend fun awaitCalls(count: Int): List<OpenCall> = _calls.first { it.size >= count }
}

internal data class RadioCall(val item: ItemId, val next: Next?)

internal class FakeRadio(
    var handler: suspend (ItemId, Next?) -> Answer<ItemList> = { _, _ ->
        Answer.Ok(ItemList(emptyList()))
    },
) : Radio {
    private val _calls = MutableStateFlow<List<RadioCall>>(emptyList())

    val calls: StateFlow<List<RadioCall>> = _calls.asStateFlow()

    override suspend fun after(item: ItemId, next: Next?): Answer<ItemList> {
        _calls.update { it + RadioCall(item, next) }
        return handler(item, next)
    }

    suspend fun awaitCalls(count: Int): List<RadioCall> = _calls.first { it.size >= count }
}

internal data class SessionRow(
    val entryId: String?,
    val positionMs: Long,
    val ended: Boolean,
    val shuffled: Boolean,
    val repeat: String,
)

internal data class QueueEntryRow(
    val id: String,
    val itemId: String,
    val position: Long,
    val originalPosition: Long,
)

internal data class ProgressRow(
    val itemId: String,
    val positionMs: Long?,
    val place: String?,
    val fraction: Double,
    val updatedAtMs: Long,
)

internal data class MarkRow(
    val itemId: String,
    val savedAtMs: Long?,
    val likedAtMs: Long?,
    val finishedAtMs: Long?,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class PlaybackHarness(val baseNowMs: Long = 1_700_000_000_000L) {
    val folder: File = Files.createTempDirectory("vehicoule-playback").toFile()
    val dbPath: String = File(folder, "library.db").path
    val database = Database(dbPath)
    private val scopes = mutableListOf<CoroutineScope>()

    fun TestScope.nowMs(): Long = baseNowMs + testScheduler.currentTime

    fun childScope(parentContext: CoroutineContext): CoroutineScope =
        CoroutineScope(parentContext + SupervisorJob(parentContext.job)).also { scopes += it }

    fun player(
        scope: CoroutineScope,
        sound: Sound = FakeSound(autoStart = true),
        opener: Opener = FakeOpener(),
        radio: Radio = FakeRadio(),
        inside: Inside = FakeInside(),
        now: () -> Long = { baseNowMs },
        random: Random = Random(42),
        connection: StateFlow<Connection> = FakeNetwork().connection,
    ): QueuePlayer {
        val dispatcher = scope.coroutineContext[ContinuationInterceptor] as? TestDispatcher
        val timeSource = dispatcher?.scheduler?.timeSource ?: TimeSource.Monotonic
        return QueuePlayer(
            database,
            opener,
            radio,
            inside,
            sound,
            connection,
            scope,
            now,
            random,
            timeSource,
        )
    }

    fun TestScope.player(
        sound: Sound = FakeSound(autoStart = true),
        opener: Opener = FakeOpener(),
        radio: Radio = FakeRadio(),
        inside: Inside = FakeInside(),
        random: Random = Random(42),
        scope: CoroutineScope = childScope(backgroundScope.coroutineContext),
        connection: StateFlow<Connection> = FakeNetwork().connection,
    ): QueuePlayer =
        player(
            scope,
            sound,
            opener,
            radio,
            inside,
            now = { baseNowMs + testScheduler.currentTime },
            random = random,
            connection = connection,
        )

    suspend fun close() {
        for (scope in scopes) {
            val dispatcher = scope.coroutineContext[ContinuationInterceptor] as? TestDispatcher
            scope.cancel()
            // Another thread may hand over its turn after the end of the test, when nobody runs it.
            while (true) {
                dispatcher?.scheduler?.runCurrent()
                if (scope.coroutineContext.job.isCompleted) break
                Thread.sleep(1)
            }
        }
        scopes.clear()
        database.close()
        folder.deleteRecursively()
    }

    suspend fun ensureSchema() {
        database.use {}
    }

    suspend fun insertUserList(
        listId: ItemId,
        title: String,
        entries: List<Triple<EntryId, Item, Long>>,
    ) {
        database.use { entries.forEach { (_, item, _) -> keep(item) } }
        withRawDriver { driver ->
            driver.execute(
                null,
                "INSERT INTO user_list(id, universe, title, created_at_ms, updated_at_ms) VALUES (?, 'music', ?, 1, 1)",
                2,
            ) {
                bindString(0, listId.value)
                bindString(1, title)
            }
            for ((entryId, item, position) in entries) {
                driver.execute(
                    null,
                    "INSERT INTO user_list_entry(id, list_id, item_id, position, added_at_ms) VALUES (?, ?, ?, ?, 1)",
                    4,
                ) {
                    bindString(0, entryId.value)
                    bindString(1, listId.value)
                    bindString(2, item.id.value)
                    bindLong(3, position)
                }
            }
        }
    }

    fun readSession(): SessionRow? = withRawDriver { driver ->
        driver
            .executeQuery(
                null,
                "SELECT entry_id, position_ms, ended, shuffled, repeat FROM session WHERE present = 1",
                { cursor ->
                    QueryResult.Value(
                        if (cursor.next().value) {
                            SessionRow(
                                entryId = cursor.getString(0),
                                positionMs = cursor.getLong(1) ?: 0L,
                                ended = (cursor.getLong(2) ?: 0L) != 0L,
                                shuffled = (cursor.getLong(3) ?: 0L) != 0L,
                                repeat = cursor.getString(4) ?: "",
                            )
                        } else {
                            null
                        },
                    )
                },
                0,
            )
            .value
    }

    fun readQueueEntries(): List<QueueEntryRow> = withRawDriver { driver ->
        driver
            .executeQuery(
                null,
                "SELECT q.id, q.item_id, q.position, q.original_position FROM queue_entry q " +
                    "JOIN session s ON s.universe = q.universe AND s.present = 1 ORDER BY q.position",
                { cursor ->
                    val rows = mutableListOf<QueueEntryRow>()
                    while (cursor.next().value) {
                        rows +=
                            QueueEntryRow(
                                id = cursor.getString(0)!!,
                                itemId = cursor.getString(1)!!,
                                position = cursor.getLong(2)!!,
                                originalPosition = cursor.getLong(3)!!,
                            )
                    }
                    QueryResult.Value(rows)
                },
                0,
            )
            .value
    }

    fun readProgress(): List<ProgressRow> = withRawDriver { driver ->
        driver
            .executeQuery(
                null,
                "SELECT item_id, position_ms, place, fraction, updated_at_ms FROM progress",
                { cursor ->
                    val rows = mutableListOf<ProgressRow>()
                    while (cursor.next().value) {
                        rows +=
                            ProgressRow(
                                itemId = cursor.getString(0)!!,
                                positionMs = cursor.getLong(1),
                                place = cursor.getString(2),
                                fraction = cursor.getDouble(3)!!,
                                updatedAtMs = cursor.getLong(4)!!,
                            )
                    }
                    QueryResult.Value(rows)
                },
                0,
            )
            .value
    }

    fun readMarks(): List<MarkRow> = withRawDriver { driver ->
        driver
            .executeQuery(
                null,
                "SELECT item_id, saved_at_ms, liked_at_ms, finished_at_ms FROM mark",
                { cursor ->
                    val rows = mutableListOf<MarkRow>()
                    while (cursor.next().value) {
                        rows +=
                            MarkRow(
                                itemId = cursor.getString(0)!!,
                                savedAtMs = cursor.getLong(1),
                                likedAtMs = cursor.getLong(2),
                                finishedAtMs = cursor.getLong(3),
                            )
                    }
                    QueryResult.Value(rows)
                },
                0,
            )
            .value
    }

    suspend fun awaitSession(predicate: (SessionRow?) -> Boolean): SessionRow? {
        var tick = 0
        return database.watch("session") { ++tick }.map { readSession() }.first(predicate)
    }

    private fun <T> withRawDriver(block: (SqliteDriver) -> T): T =
        SqliteDriver(dbPath) {}
            .use { driver ->
                driver.executeQuery(null, "PRAGMA foreign_keys = ON", { QueryResult.Unit }, 0)
                driver.executeQuery(null, "PRAGMA busy_timeout = 5000", { QueryResult.Unit }, 0)
                block(driver)
            }
}

internal fun track(
    id: String,
    title: String = "Track $id",
    durationMs: Long? = 180_000L,
    creators: List<Creator> = emptyList(),
    codes: Codes = Codes(),
    parent: Parent? = null,
    source: Source? = null,
): Item =
    Item(
        id = ItemId(id),
        universe = Universe.MUSIC,
        kind = Kind.TRACK,
        title = title,
        creators = creators,
        durationMs = durationMs,
        codes = codes,
        parent = parent,
        source = source,
    )

internal fun mediaItem(
    id: String,
    kind: Kind,
    durationMs: Long? = 100_000L,
): Item =
    Item(
        id = ItemId(id),
        universe =
            when (kind) {
                Kind.FILM,
                Kind.SERIES,
                Kind.EPISODE -> Universe.VIDEO
                Kind.BOOK,
                Kind.CHAPTER -> Universe.BOOKS
                else -> Universe.MUSIC
            },
        kind = kind,
        title = "${kind.name} $id",
        durationMs = durationMs,
    )
