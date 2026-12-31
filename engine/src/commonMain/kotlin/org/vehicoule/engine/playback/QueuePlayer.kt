package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Sound

internal interface TransportHost {
    val playQueue: PlayQueue

    fun post(block: () -> Unit)

    fun publish()

    fun persistSession(includeProgress: Boolean, explicitPosMs: Long? = null)

    fun clearPrep()

    fun onPreparedFailed(load: Long)

    fun clearPrepCooldown(entryId: EntryId)

    fun refreshPrep(explicitPosMs: Long? = null)

    fun advanceTo(index: Int)

    fun onTrackEnded(endPos: Long)

    fun onStarted(load: Long)
}

/**
 * The queue and its rules, above whatever makes the sound. All the work happens in [scope], one
 * command at a time. [now] is in milliseconds since 1970.
 */
internal class QueuePlayer(
    private val database: Database,
    private val opener: Opener,
    private val radio: Radio,
    private val sound: Sound,
    connection: StateFlow<Connection>,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val random: Random = Random,
    timeSource: TimeSource = TimeSource.Monotonic,
) : Player, TransportHost {
    private sealed interface ActorMsg {
        class Run(val block: suspend () -> Unit) : ActorMsg

        class Flush(val ack: CompletableDeferred<Unit>) : ActorMsg
    }

    private val _queue = MutableStateFlow(Queue())
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val queue: StateFlow<Queue> = _queue.asStateFlow()

    private val inbox = Channel<ActorMsg>(Channel.UNLIMITED)
    private val store = SessionStore(database, scope)
    private val restoredDone = CompletableDeferred<Unit>()
    private val origin = timeSource.markNow()

    private fun elapsedMs() = origin.elapsedNow().inWholeMilliseconds

    private val transport = Transport(opener, sound, store, scope, now, ::elapsedMs, this)
    private val preparer: NextPreparer =
        NextPreparer(
            opener = opener,
            sound = sound,
            scope = scope,
            now = now,
            elapsed = ::elapsedMs,
            nextLoadId = transport::nextLoadId,
            runSound = transport::runSound,
            onResult = { token, entryId, answer ->
                post {
                    val target = playQueue.prepareIndex(sleep)?.let { playQueue.entries[it] }
                    preparer.onDone(token, entryId, answer, target, transport.remainingMs())
                }
            },
        )
    private val radioFeed: RadioFeed =
        RadioFeed(radio, scope) { token, answer ->
            post {
                val fresh = radioFeed.onDone(token, answer, playQueue) ?: return@post
                handleAdd(fresh, next = false)
                if (fresh.isNotEmpty()) transport.goOn()
                radioFeed.maybeRefill(remainingAfterCurrent())
            }
        }

    override var playQueue: PlayQueue = PlayQueue()
        private set

    private var queueVersion = 0L
    private var sleep: Sleep? = null
    private var sleepToken = 0L
    private var sleepJob: Job? = null
    private var restoreJob: Job? = null
    private var isRestored = false
    private var userMutated = false

    /** Called before the last session was back. They apply to it. */
    private val waiting = mutableListOf<() -> Unit>()

    private val canPersist: Boolean
        get() = isRestored || userMutated

    init {
        scope.launch {
            try {
                for (msg in inbox) {
                    when (msg) {
                        is ActorMsg.Run ->
                            try {
                                msg.block()
                            } catch (e: Exception) {
                                ensureActive()
                                // A lost command is better than a dead player.
                            }
                        is ActorMsg.Flush -> {
                            if (canPersist && !transport.startGate.active) {
                                persistSession(includeProgress = true)
                            }
                            msg.ack.complete(Unit)
                        }
                    }
                }
            } finally {
                inbox.close()
                restoredDone.complete(Unit)
                while (true) {
                    val leftover = inbox.tryReceive().getOrNull() ?: break
                    if (leftover is ActorMsg.Flush) leftover.ack.complete(Unit)
                }
            }
        }
        // Listens before the first load can be asked for.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                sound.events.collect { event -> post { transport.onSoundEvent(event) } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        scope.launch {
            connection.drop(1).collectLatest {
                // One that comes and goes is not back, and a new one takes a moment to answer.
                delay(2_000L)
                if (it != Connection.NONE) post(transport::resumeAfterCut)
            }
        }
        restoreJob =
            scope.launch(Dispatchers.IO) {
                val loaded = store.load()
                post { handleRestored(loaded) }
            }
    }

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored() {
        restoredDone.await()
    }

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush() {
        val ack = CompletableDeferred<Unit>()
        if (inbox.trySend(ActorMsg.Flush(ack)).isSuccess) ack.await()
        store.flush()
    }

    override fun post(block: () -> Unit) {
        inbox.trySend(ActorMsg.Run(block))
    }

    private fun command(block: () -> Unit) = post {
        transport.stoppedAtMs = null
        if (canPersist) block() else waiting += block
    }

    override fun playAll(inside: Item, startAt: ItemId?, shuffled: Boolean): Unit = TODO()

    override fun resume(universe: Universe): Unit = TODO()

    override fun play(items: List<Item>, startAt: Int?, shuffled: Boolean) = post {
        if (items.isEmpty()) return@post
        radioFeed.cancel()
        replaceAndPlay(items, startAt ?: 0, shuffled)
    }

    override fun playList(list: ItemId, startAt: EntryId?, shuffled: Boolean) {
        // In the actor: what is asked afterwards waits for the list.
        inbox.trySend(
            ActorMsg.Run {
                store.loadList(list, startAt)?.let { (items, at) ->
                    radioFeed.cancel()
                    replaceAndPlay(items, at, shuffled)
                }
            },
        )
    }

    override fun playRadio(item: Item) = post {
        replaceAndPlay(listOf(item), startAt = 0, shuffled = false)
        radioFeed.start(item.id, remainingAfterCurrent())
    }

    override fun resume() = command {
        if (transport.status == Status.ENDED && playQueue.entries.isNotEmpty()) {
            playQueue = playQueue.copy(current = 0)
            transport.resetFailures()
            transport.beginOpen()
            persistSession(includeProgress = false)
        } else {
            transport.resume()
        }
    }

    override fun pause() = command { transport.pause() }

    override fun next() = command { playQueue.nextIndex(manual = true)?.let(::switchTo) }

    override fun previous() = command {
        if (playQueue.currentEntry == null) return@command
        val targetIdx = playQueue.previousIndex(transport.currentPositionMs())
        if (targetIdx == null) transport.seek(0L) else switchTo(targetIdx)
    }

    override fun seek(positionMs: Long) = command { transport.seek(positionMs) }

    override fun stop() = command { transport.stop() }

    override fun jump(entry: EntryId) = command {
        val idx = playQueue.jumpIndex(entry)
        if (idx >= 0) switchTo(idx)
    }

    override fun addNext(items: List<Item>) = command { handleAdd(items, next = true) }

    override fun addLast(items: List<Item>) = command { handleAdd(items, next = false) }

    override fun remove(entry: EntryId) = command { handleRemove(entry) }

    override fun move(entry: EntryId, before: EntryId?) = command {
        applyQueueEdit(playQueue.move(entry, before), bumpVersion = true)
    }

    override fun shuffle(on: Boolean) = command {
        applyQueueEdit(playQueue.shuffle(on, random), bumpVersion = true)
    }

    override fun repeat(mode: Repeat) = command {
        if (playQueue.repeat != mode) {
            applyQueueEdit(playQueue.copy(repeat = mode), bumpVersion = false)
        }
    }

    override fun sleep(timer: Sleep?) = command { handleSleep(timer) }

    private fun applyQueueEdit(next: PlayQueue, bumpVersion: Boolean) {
        if (next === playQueue) return
        playQueue = next
        if (bumpVersion) queueVersion++
        publish()
        persistSession(includeProgress = false)
        refreshPrep()
        radioFeed.maybeRefill(remainingAfterCurrent())
    }

    private fun replaceAndPlay(items: List<Item>, startAt: Int, shuffled: Boolean) {
        markUserMutated()
        transport.stoppedAtMs = null
        transport.finalizeTrack(naturalEnd = false)
        transport.problem = null
        transport.resetFailures()
        preparer.clearAllCooldowns()
        playQueue = playQueue.replace(items, startAt, shuffled, random)
        queueVersion++
        transport.beginOpen()
        persistSession(includeProgress = false)
    }

    private fun switchTo(index: Int) {
        transport.finalizeTrack(naturalEnd = false)
        transport.resetFailures()
        advanceTo(index)
    }

    private fun handleAdd(items: List<Item>, next: Boolean) {
        if (items.isEmpty()) return
        val wasEmpty = playQueue.entries.isEmpty()
        val added = if (next) playQueue.current + 1 else playQueue.entries.size
        playQueue = if (next) playQueue.addNext(items) else playQueue.addLast(items)
        queueVersion++
        val ended = transport.status == Status.ENDED
        // What comes after the end plays next.
        if (ended) playQueue = playQueue.copy(current = added)
        if (wasEmpty || ended) transport.clearActivePlayback(Status.PAUSED)
        publish()
        persistSession(includeProgress = false)
        if (!wasEmpty) refreshPrep()
    }

    private fun handleRemove(entry: EntryId) {
        when (val outcome = playQueue.remove(entry)) {
            RemoveOutcome.Unchanged -> return
            is RemoveOutcome.Emptied -> {
                transport.finalizeTrack(naturalEnd = false)
                radioFeed.cancel()
                playQueue = outcome.queue
                queueVersion++
                transport.clearActivePlayback(Status.STOPPED, stopSound = true)
                publish()
                persistSession(includeProgress = false)
            }
            is RemoveOutcome.KeptCurrent -> applyQueueEdit(outcome.queue, bumpVersion = true)
            is RemoveOutcome.CurrentChanged -> {
                val wasPlaying = transport.wantPlay
                transport.finalizeTrack(naturalEnd = false)
                playQueue = outcome.queue
                queueVersion++
                if (!outcome.pauseAtZero && wasPlaying) {
                    transport.beginOpen()
                } else {
                    transport.clearActivePlayback(Status.PAUSED, stopSound = true)
                    publish()
                }
                persistSession(includeProgress = false)
                radioFeed.maybeRefill(remainingAfterCurrent())
            }
        }
    }

    private fun handleSleep(timer: Sleep?) {
        sleepJob?.cancel()
        sleepJob = null
        val token = ++sleepToken
        sleep = timer
        if (timer is Sleep.After) {
            val delayMs = timer.duration.inWholeMilliseconds.coerceAtLeast(0L)
            sleepJob = scope.launch {
                delay(delayMs)
                post {
                    if (token == sleepToken) {
                        sleep = null
                        pause()
                    }
                }
            }
        }
        publish()
        refreshPrep()
    }

    private fun handleRestored(loaded: LoadedSession?) {
        isRestored = true
        if (!userMutated && loaded != null) {
            playQueue = loaded.queue
            queueVersion++
            store.markQueuePersisted(queueVersion)
            val status =
                if (loaded.queue.entries.isEmpty()) Status.STOPPED
                else if (loaded.ended) Status.ENDED else Status.PAUSED
            transport.clearActivePlayback(status, saved = loaded)
            publish()
        }
        waiting.forEach { it() }
        waiting.clear()
        restoredDone.complete(Unit)
    }

    override fun onStarted(load: Long) {
        val taken = preparer.takeStarted(load)
        val idx = taken?.let { playQueue.jumpIndex(it.first) } ?: -1
        // Taken back too late: the current one ended, and this one must not sound.
        if (idx < 0 || idx != playQueue.prepareIndex(sleep)) return transport.endedInto()
        val playable = taken?.second
        transport.leaveAtEnd()
        playQueue = playQueue.copy(current = idx)
        transport.acceptStarted(load, playQueue.currentEntry!!.item, playable)
        publish()
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(remainingAfterCurrent())
        refreshPrep()
    }

    override fun onTrackEnded(endPos: Long) {
        val nextIdx = playQueue.nextIndex(manual = false)
        val sleepEnd = sleep == Sleep.EndOfItem
        if (sleepEnd) sleep = null
        if (nextIdx == null) {
            transport.clearActivePlayback(Status.ENDED, posMs = endPos, stopSound = true)
            publish()
            persistSession(includeProgress = false)
            return
        }
        if (sleepEnd || !transport.wantPlay) {
            playQueue = playQueue.copy(current = nextIdx)
            transport.clearActivePlayback(Status.PAUSED, stopSound = true)
            radioFeed.maybeRefill(remainingAfterCurrent())
            publish()
            persistSession(includeProgress = false)
            return
        }
        advanceTo(nextIdx)
    }

    override fun advanceTo(index: Int) {
        playQueue = playQueue.copy(current = index)
        transport.beginOpen()
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(remainingAfterCurrent())
    }

    override fun clearPrep() = preparer.clear()

    override fun onPreparedFailed(load: Long) = preparer.onFailed(load)

    override fun clearPrepCooldown(entryId: EntryId) = preparer.clearCooldown(entryId)

    override fun refreshPrep(explicitPosMs: Long?) {
        val target = playQueue.prepareIndex(sleep)?.let { playQueue.entries[it] }
        preparer.refresh(
            target,
            transport.remainingMs(explicitPosMs),
            transport.status == Status.PLAYING,
        )
    }

    override fun persistSession(includeProgress: Boolean, explicitPosMs: Long?) {
        if (!canPersist || (store.unread && !userMutated)) return
        val pos = (explicitPosMs ?: transport.currentPositionMs()).coerceAtLeast(0L)
        transport.markSavedNow()
        store.submitSession(
            SessionSnapshot(
                queueVersion = queueVersion,
                queue = playQueue,
                positionMs = pos,
                ended = transport.status == Status.ENDED,
                durationMs = transport.durationMs,
                listen = transport.tracker.snapshot(),
            ),
        )
        if (includeProgress && !transport.startGate.active) {
            transport.tracker.saveProgress(pos, transport.durationMs, now(), store::submitSide)
        }
    }

    /** Always publishes queue before state so both never disagree. */
    override fun publish() {
        _queue.value = playQueue.toApiQueue()
        _state.value =
            PlayerState(
                current = playQueue.currentEntry,
                status = transport.status,
                clock = transport.clockValue,
                durationMs = transport.durationMs,
                shuffled = playQueue.shuffled,
                repeat = playQueue.repeat,
                sleep = sleep,
                problem = transport.problem,
            )
    }

    private fun markUserMutated() {
        if (!userMutated) {
            userMutated = true
            waiting.forEach { it() }
            waiting.clear()
            restoreJob?.cancel()
            restoredDone.complete(Unit)
        }
    }

    private fun remainingAfterCurrent(): Int =
        if (playQueue.current >= 0) playQueue.entries.lastIndex - playQueue.current else 0
}
