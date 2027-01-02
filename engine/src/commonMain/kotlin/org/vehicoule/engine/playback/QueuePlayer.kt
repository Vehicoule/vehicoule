package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Problem
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Sound
import org.vehicoule.engine.online.playable

/**
 * The queue and its rules, above whatever makes the sound. All the work happens in [scope], one
 * command at a time. [now] is in milliseconds since 1970.
 */
internal class QueuePlayer(
    private val database: Database,
    private val opener: Opener,
    private val radio: Radio,
    private val inside: Inside,
    private val sound: Sound,
    connection: StateFlow<Connection>,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val random: Random = Random,
    timeSource: TimeSource = TimeSource.Monotonic,
) : Player, TransportHost {
    private val _queue = MutableStateFlow(Queue())
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    override val queue: StateFlow<Queue> = _queue.asStateFlow()

    private val store = SessionStore(database, scope)
    private val restoredDone = CompletableDeferred<Unit>()
    private val turns = Turns(scope) { restoredDone.complete(Unit) }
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
            onResult = { token, entryId, answer ->
                post {
                    preparer.onDone(token, entryId, answer, toPrepare(), transport.remainingMs())
                }
            },
        )
    private val radioFeed: RadioFeed =
        RadioFeed(radio, scope) { token, answer ->
            post {
                when (val found = radioFeed.onDone(token, answer, playQueue)) {
                    null -> {}
                    is Answer.Failed -> report(found.problem)
                    is Answer.Ok -> {
                        append(found.value)
                        radioFeed.maybeRefill(playQueue.remaining)
                    }
                }
            }
        }
    private val wholeGroup =
        WholeGroup(
            inside,
            scope,
            turns::add,
            { items, startAt, shuffled, sounds ->
                radioFeed.cancel()
                replaceAndPlay(items, startAt, shuffled, sounds)
            },
            ::append,
            ::report,
        )
    private val additions =
        Additions(inside, scope, turns::add, ::queueOf, ::insert, onProblem = { report(it) })

    /** The present queue. Those of the other universes are only in the database. */
    override var playQueue: PlayQueue = PlayQueue()
        private set

    /** The one of [playQueue]. Null until the last session is back or something plays. */
    private var universe: Universe? = null

    private val sleepTimer = SleepTimer(scope, turns) { pause() }

    /** Before that, nothing is written: what was kept is not known. */
    private var isRestored = false
    private var userMutated = false

    /** There may be a queue, but it could not be read: only a new one may replace it. */
    private var unread = false

    /** Called before the last session was back. They apply to it. */
    private val waiting = mutableListOf<suspend () -> Unit>()

    init {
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
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching { store.loadLast() }
            turns.add { handleRestored(loaded) }
        }
    }

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored() {
        restoredDone.await()
    }

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush() {
        turns.await {
            if (!transport.startGate.active) persistSession(includeProgress = true)
        }
        store.flush()
    }

    override fun post(block: () -> Unit) = turns.add { block() }

    private fun command(block: suspend () -> Unit) = turns.add {
        transport.stoppedAtMs = null
        if (isRestored) block() else waiting += block
    }

    override fun play(items: List<Item>, startAt: Int?, shuffled: Boolean) = turns.add {
        if (items.isEmpty()) return@add
        stopFeeding()
        replaceAndPlay(items, startAt, shuffled)
    }

    override fun playAll(inside: Item, startAt: ItemId?, shuffled: Boolean) {
        val isSeen = state.value.current != null
        command {
            forgetProblem()
            wholeGroup.start(inside, startAt, shuffled, isSeen && isPaused())
        }
    }

    // In turn: what is asked afterwards waits for the list.
    override fun playList(list: ItemId, startAt: EntryId?, shuffled: Boolean) = turns.add {
        store.loadList(list, startAt)?.let { (items, at) ->
            stopFeeding()
            replaceAndPlay(items, at, shuffled)
        }
    }

    override fun playRadio(item: Item) = turns.add {
        // It starts from a song: an album would take the place of the queue, and not sound.
        if (item.kind !in playable) return@add
        stopFeeding()
        replaceAndPlay(listOf(item), startAt = 0, shuffled = false)
        radioFeed.start(item.id, playQueue.remaining)
    }

    override fun resume() = command { playOn() }

    override fun resume(items: List<Item>) {
        // What the user saw: something else may be waiting for its turn already.
        val seen = queue.value.entries.singleOrNull()
        command {
            playOn()
            val alone = playQueue.entries.singleOrNull()
            // More of what was asked for is on its way.
            val grows = wholeGroup.plays || radioFeed.active
            if (alone != null && alone.id == seen?.id && !grows)
                wholeGroup.follow(items, alone.item.id)
        }
    }

    override fun resume(universe: Universe) = command {
        if (universe != this.universe) {
            if (queueOf(universe).entries.isEmpty()) return@command wholeGroup.goOn(false)
            // It may add to that queue.
            stopFeeding()
            val kept = store.load(universe) ?: return@command
            transport.pause()
            transport.finalizeTrack(naturalEnd = false)
            persistSession(includeProgress = false)
            bringBack(kept)
            unread = false
        }
        playOn()
        persistSession(includeProgress = false)
    }

    /**
     * What the user asks gets its own answer, even the same one again. One about what failed before
     * the current entry stays.
     */
    private fun forgetProblem() {
        val failed = transport.failures.failed
        if (failed != null && failed.id != playQueue.currentEntry?.id) return
        transport.failures.report(null)
        publish()
    }

    private fun isPaused() = playQueue.currentEntry != null && !transport.wantPlay

    private suspend fun playOn() {
        forgetProblem()
        wholeGroup.goOn(isPaused())
        if (transport.status == Status.ENDED && playQueue.entries.isNotEmpty()) {
            playQueue = playQueue.copy(current = 0)
            transport.failures.resetConsecutive()
            transport.beginOpen()
            persistSession(includeProgress = false)
        } else {
            transport.resume()
        }
    }

    override fun pause() = command {
        wholeGroup.sounds = false
        transport.pause()
    }

    override fun next() = command { playQueue.nextIndex(manual = true)?.let(::switchTo) }

    override fun previous() = command {
        if (playQueue.currentEntry == null) return@command
        val targetIdx = playQueue.previousIndex(transport.sinceStartMs())
        if (targetIdx == null) transport.restart() else switchTo(targetIdx)
    }

    override fun seek(positionMs: Long) = command { transport.seek(positionMs) }

    override fun stop() = command {
        wholeGroup.sounds = false
        transport.stop()
    }

    override fun jump(entry: EntryId) = command {
        val idx = playQueue.jumpIndex(entry)
        if (idx >= 0) switchTo(idx)
    }

    override fun addNext(items: List<Item>) = add(items, next = true)

    override fun addLast(items: List<Item>) = add(items, next = false)

    private fun add(items: List<Item>, next: Boolean) = command {
        forgetProblem()
        val (later, now) = items.partition { it.universe == wholeGroup.opens }
        additions.add(now, next)
        if (later.isNotEmpty()) wholeGroup.hold { additions.add(later, next) }
    }

    override fun remove(entry: EntryId) = command { handleRemove(entry) }

    override fun move(entry: EntryId, before: EntryId?) = command {
        applyQueueEdit(playQueue.move(entry, before))
    }

    override fun shuffle(on: Boolean) = command {
        applyQueueEdit(playQueue.shuffle(on, random))
    }

    override fun repeat(mode: Repeat) = command {
        if (playQueue.repeat != mode) applyQueueEdit(playQueue.copy(repeat = mode))
    }

    override fun sleep(timer: Sleep?) = command {
        sleepTimer.set(timer)
        publish()
        refreshPrep()
    }

    private fun applyQueueEdit(next: PlayQueue) {
        if (next === playQueue) return
        playQueue = next
        publish()
        persistSession(includeProgress = false)
        refreshPrep()
        radioFeed.maybeRefill(playQueue.remaining)
    }

    /** Nothing more comes into the queue by itself. */
    private suspend fun stopFeeding() {
        replaceLastSession()
        radioFeed.cancel()
        wholeGroup.cancel()
    }

    private suspend fun replaceAndPlay(
        items: List<Item>,
        startAt: Int?,
        shuffled: Boolean,
        sounds: Boolean = true,
    ) {
        transport.stoppedAtMs = null
        transport.finalizeTrack(naturalEnd = false)
        val wanted = items.universe(startAt)
        if (universe != wanted) {
            // An empty one is written already.
            if (playQueue.entries.isNotEmpty()) persistSession(includeProgress = false)
            if (universe != null) playQueue = PlayQueue(repeat = store.repeatOf(wanted))
            universe = wanted
        }
        additions.forget(wanted)
        transport.failures.resetConsecutive()
        preparer.clearAllCooldowns()
        playQueue = playQueue.replace(items, startAt, shuffled, random)
        unread = false
        transport.beginOpen(play = sounds)
        persistSession(includeProgress = false)
        restoredDone.complete(Unit)
    }

    private fun switchTo(index: Int) {
        transport.finalizeTrack(naturalEnd = false)
        transport.failures.resetConsecutive()
        moveTo(index, preparer.take(playQueue.entries[index].id))
    }

    /** What was found goes last. */
    private fun append(items: List<Item>) =
        handleAdd(items.map(::newEntry), playQueue.place(next = false))

    private suspend fun queueOf(wanted: Universe): PlayQueue =
        if (wanted == universe) playQueue else store.load(wanted)?.queue ?: PlayQueue()

    private suspend fun insert(wanted: Universe, added: List<Entry>, place: Place) {
        // An empty queue gives way: what is added would show nowhere.
        if (wanted != universe && isRestored && playQueue.entries.isEmpty()) {
            val kept = store.load(wanted)
            if (kept != null) bringBack(kept) else playQueue = PlayQueue()
            universe = wanted
            unread = false
        }
        if (wanted == universe) handleAdd(added, place) else store.add(wanted, added, place)
    }

    /** It plays if the music stopped for want of it. */
    private fun handleAdd(added: List<Entry>, place: Place) {
        val wasEmpty = playQueue.entries.isEmpty()
        val ended = transport.status == Status.ENDED
        playQueue = playQueue.add(added, place, ended)
        if (wasEmpty || ended) transport.clearActivePlayback(Status.PAUSED)
        publish()
        persistSession(includeProgress = false)
        if (!wasEmpty) refreshPrep()
        transport.goOn()
    }

    private suspend fun handleRemove(entry: EntryId) {
        when (val outcome = playQueue.remove(entry)) {
            RemoveOutcome.Unchanged -> return
            is RemoveOutcome.Emptied -> {
                transport.finalizeTrack(naturalEnd = false)
                playQueue = outcome.queue
                transport.clearActivePlayback(Status.STOPPED, stopSound = true)
                publish()
                persistSession(includeProgress = false)
                stopFeeding()
            }
            is RemoveOutcome.KeptCurrent -> applyQueueEdit(outcome.queue)
            is RemoveOutcome.CurrentChanged -> {
                val wasPlaying = transport.wantPlay
                transport.finalizeTrack(naturalEnd = false)
                playQueue = outcome.queue
                if (!outcome.pauseAtZero && wasPlaying) {
                    transport.beginOpen()
                } else {
                    transport.clearActivePlayback(Status.PAUSED, stopSound = true)
                    publish()
                }
                persistSession(includeProgress = false)
                radioFeed.maybeRefill(playQueue.remaining)
            }
        }
    }

    private suspend fun handleRestored(loaded: Result<LoadedSession?>) {
        if (!userMutated) {
            isRestored = true
            unread = loaded.isFailure
            universe = Universe.MUSIC
            loaded.getOrNull()?.let(::bringBack)
            runWaiting()
        }
        restoredDone.complete(Unit)
    }

    private suspend fun runWaiting() {
        waiting.forEach { attempt(it) }
        waiting.clear()
    }

    /** Silent, where it was left. */
    private fun bringBack(kept: LoadedSession) {
        universe = kept.universe
        playQueue = kept.queue
        store.markRead(kept.universe, kept.queue)
        transport.clearActivePlayback(kept.status, saved = kept)
        publish()
    }

    /** About no entry: what stopped the current one says more, and tells when to go on. */
    private fun report(problem: Problem, always: Boolean = false) {
        val failed = transport.failures.failed
        if (!always && failed != null && failed.id == playQueue.currentEntry?.id) return
        transport.failures.report(problem)
        publish()
    }

    override fun onStarted(load: Long) {
        val taken = preparer.takeStarted(load)
        val idx = taken?.let { playQueue.jumpIndex(it.first) } ?: -1
        // Taken back too late: the current one ended, and this one must not sound.
        if (idx < 0 || idx != playQueue.prepareIndex(sleepTimer.sleep)) return transport.endedInto()
        val playable = taken?.second
        transport.leaveAtEnd()
        playQueue = playQueue.copy(current = idx)
        transport.acceptStarted(load, playQueue.currentEntry!!.item, playable)
        publish()
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(playQueue.remaining)
        refreshPrep()
    }

    override fun onTrackEnded(endPos: Long) {
        val nextIdx = playQueue.nextIndex(manual = false)
        val sleepEnd = sleepTimer.sleep == Sleep.EndOfItem
        val goesOn = !sleepEnd && transport.wantPlay
        if (sleepEnd) sleepTimer.set(null)
        if (nextIdx == null) {
            transport.clearActivePlayback(Status.ENDED, posMs = endPos, stopSound = true)
            // More may be on its way.
            if (goesOn) transport.stoppedAtMs = now()
        } else if (goesOn) {
            return advanceTo(nextIdx)
        } else {
            playQueue = playQueue.copy(current = nextIdx)
            transport.clearActivePlayback(Status.PAUSED, stopSound = true)
            radioFeed.maybeRefill(playQueue.remaining)
        }
        publish()
        persistSession(includeProgress = false)
    }

    override fun advanceTo(index: Int) = moveTo(index, null)

    private fun moveTo(index: Int, ready: Ready?) {
        playQueue = playQueue.copy(current = index)
        transport.beginOpen(ready = ready)
        persistSession(includeProgress = false)
        radioFeed.maybeRefill(playQueue.remaining)
    }

    override fun clearPrep() = preparer.clear()

    override fun onPreparedFailed(load: Long) = preparer.onFailed(load)

    override fun clearPrepCooldown(entryId: EntryId) = preparer.clearCooldown(entryId)

    override fun refreshPrep(explicitPosMs: Long?) {
        val isPlaying = transport.status == Status.PLAYING
        preparer.refresh(toPrepare(), transport.remainingMs(explicitPosMs), isPlaying)
    }

    private fun toPrepare(): Entry? =
        playQueue.prepareIndex(sleepTimer.sleep)?.let { playQueue.entries[it] }

    override fun persistSession(includeProgress: Boolean, explicitPosMs: Long?) {
        val universe = universe ?: return
        if (!isRestored || unread) return
        val pos = (explicitPosMs ?: transport.currentPositionMs()).coerceAtLeast(0L)
        transport.saves.done()
        store.submitSession(sessionOf(transport, universe, pos))
        if (includeProgress && !transport.startGate.active) {
            transport.tracker.saveProgress(pos, transport.durationMs, now(), store::submitSide)
        }
    }

    /** Always publishes queue before state so both never disagree. */
    override fun publish() {
        _queue.value = playQueue.toApiQueue()
        _state.value = stateOf(transport, sleepTimer.sleep)
    }

    /** What plays now takes the place of the last session, which is not back yet. */
    private suspend fun replaceLastSession() {
        if (isRestored || userMutated) return
        userMutated = true
        // In the order they were asked, so before what plays now.
        runWaiting()
        isRestored = true
    }
}
