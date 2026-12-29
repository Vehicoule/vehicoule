package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.vehicoule.engine.Database
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Sound

/**
 * The queue and its rules, above whatever makes the sound. All the work happens in [scope], one
 * command at a time. [now] is in milliseconds since 1970.
 */
internal class QueuePlayer(
    private val database: Database,
    private val opener: Opener,
    private val radio: Radio,
    private val sound: Sound,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val random: Random = Random,
) : Player, TransportHost {
    private sealed interface ActorMsg {
        class Run(val block: () -> Unit) : ActorMsg

        class Flush(val ack: CompletableDeferred<Unit>) : ActorMsg
    }

    private val _queue = MutableStateFlow(Queue())
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val queue: StateFlow<Queue> = _queue.asStateFlow()

    private val inbox = Channel<ActorMsg>(Channel.UNLIMITED)
    private val store = SessionStore(database, scope)
    private val restoredDone = CompletableDeferred<Unit>()
    private val transport = Transport(opener, sound, store, scope, now, this)
    private val preparer: NextPreparer =
        NextPreparer(
            opener = opener,
            sound = sound,
            scope = scope,
            now = now,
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
                if (fresh.isNotEmpty()) {
                    applyQueueEdit(playQueue.addLast(fresh), bumpVersion = true)
                }
                radioFeed.maybeRefill(remainingAfterCurrent())
            }
        }

    override var playQueue: PlayQueue = PlayQueue()
        private set

    private var queueVersion = 0L
    private var sleep: Sleep? = null
    private var sleepToken = 0L
    private var sleepJob: Job? = null
    private var listToken = 0L
    private var listJob: Job? = null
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
                                if (e is CancellationException) throw e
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

    private fun command(block: () -> Unit) = post { if (canPersist) block() else waiting += block }

    override fun play(items: List<Item>, startAt: Int, shuffled: Boolean) = post {
        if (items.isEmpty()) return@post
        radioFeed.cancel()
        cancelListLoad()
        replaceAndPlay(items, startAt, shuffled)
    }

    override fun playList(list: ItemId, startAt: EntryId?, shuffled: Boolean) = post {
        cancelListLoad()
        val token = ++listToken
        listJob =
            scope.launch(Dispatchers.IO) {
                val loaded = store.loadList(list, startAt) ?: return@launch
                post {
                    if (token != listToken || loaded.first.isEmpty()) return@post
                    radioFeed.cancel()
                    replaceAndPlay(loaded.first, loaded.second, shuffled)
                }
            }
    }

    override fun playRadio(item: Item) = post {
        cancelListLoad()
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
    }

    private fun replaceAndPlay(items: List<Item>, startAt: Int, shuffled: Boolean) {
        markUserMutated()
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
        playQueue = playQueue.copy(current = index)
        transport.beginOpen()
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(remainingAfterCurrent())
    }

    private fun handleAdd(items: List<Item>, next: Boolean) {
        if (items.isEmpty()) return
        val wasEmpty = playQueue.entries.isEmpty()
        playQueue = if (next) playQueue.addNext(items) else playQueue.addLast(items)
        queueVersion++
        if (wasEmpty) transport.clearActivePlayback(Status.PAUSED)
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
            is RemoveOutcome.KeptCurrent -> {
                applyQueueEdit(outcome.queue, bumpVersion = true)
                radioFeed.maybeRefill(remainingAfterCurrent())
            }
            is RemoveOutcome.CurrentChanged -> {
                val wasPlaying =
                    transport.status == Status.PLAYING ||
                        (transport.status == Status.LOADING && transport.wantPlay)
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
                        transport.pause()
                    }
                }
            }
        }
        publish()
        refreshPrep()
    }

    private fun handleRestored(loaded: LoadedSession?) {
        isRestored = true
        if (!userMutated && loaded != null && loaded.queue.entries.isNotEmpty()) {
            playQueue = loaded.queue
            queueVersion++
            store.markQueuePersisted(queueVersion)
            val status = if (loaded.ended) Status.ENDED else Status.PAUSED
            transport.clearActivePlayback(status, posMs = loaded.positionMs)
            publish()
        }
        waiting.forEach { it() }
        waiting.clear()
        restoredDone.complete(Unit)
    }

    override fun onStarted(load: Long) {
        val (entryId, playable) = preparer.takeStarted(load) ?: return
        val idx = playQueue.jumpIndex(entryId)
        if (idx < 0) return
        transport.finalizeTrack(naturalEnd = true)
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
            transport.clearActivePlayback(Status.ENDED, posMs = endPos)
            publish()
            persistSession(includeProgress = false)
            return
        }
        if (sleepEnd) {
            playQueue = playQueue.copy(current = nextIdx)
            transport.clearActivePlayback(Status.PAUSED)
            radioFeed.maybeRefill(remainingAfterCurrent())
            publish()
            persistSession(includeProgress = false)
            return
        }
        // Fast-path Repeat.ONE when the current address is still valid so Sound.load fires at once.
        val media = transport.currentMedia
        val expires = transport.currentExpiresAtMs
        if (nextIdx == playQueue.current && media != null && (expires == null || now() < expires)) {
            transport.tracker.reset(playQueue.currentEntry?.item)
            transport.loadMedia(Playable(media, expires), startMs = 0L, play = true)
            persistSession(includeProgress = false)
            return
        }
        playQueue = playQueue.copy(current = nextIdx)
        transport.beginOpen()
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(remainingAfterCurrent())
    }

    override fun advanceTo(index: Int) {
        playQueue = playQueue.copy(current = index)
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(remainingAfterCurrent())
    }

    override fun clearPrep(notifySound: Boolean) = preparer.clear(notifySound)

    override fun clearPrepCooldown(entryId: EntryId) = preparer.clearCooldown(entryId)

    override fun refreshPrep(explicitPosMs: Long?) {
        if (transport.status != Status.PLAYING) return
        val target = playQueue.prepareIndex(sleep)?.let { playQueue.entries[it] }
        preparer.refresh(target, transport.remainingMs(explicitPosMs))
    }

    override fun persistSession(includeProgress: Boolean, explicitPosMs: Long?) {
        if (!canPersist) return
        val pos = (explicitPosMs ?: transport.currentPositionMs()).coerceAtLeast(0L)
        transport.markSavedNow()
        store.submitSession(
            SessionSnapshot(
                queueVersion = queueVersion,
                queue = playQueue,
                positionMs = pos,
                ended = transport.status == Status.ENDED,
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
            waiting.clear()
            restoreJob?.cancel()
            restoredDone.complete(Unit)
        }
    }

    private fun cancelListLoad() {
        listJob?.cancel()
        listJob = null
        listToken++
    }

    private fun remainingAfterCurrent(): Int =
        if (playQueue.current >= 0) playQueue.entries.lastIndex - playQueue.current else 0
}
