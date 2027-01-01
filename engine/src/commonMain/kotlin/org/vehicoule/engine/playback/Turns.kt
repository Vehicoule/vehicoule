package org.vehicoule.engine.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.vehicoule.api.Sleep

/** One command at a time, in the order they were asked. */
internal class Turns(scope: CoroutineScope, onEnd: () -> Unit) {
    private class Turn(val done: CompletableDeferred<Unit>?, val block: suspend () -> Unit)

    private val inbox = Channel<Turn>(Channel.UNLIMITED)

    init {
        scope.launch {
            try {
                for (turn in inbox) {
                    try {
                        attempt(turn.block)
                    } finally {
                        turn.done?.complete(Unit)
                    }
                }
            } finally {
                inbox.close()
                onEnd()
                while (true) {
                    val leftover = inbox.tryReceive().getOrNull() ?: break
                    leftover.done?.complete(Unit)
                }
            }
        }
    }

    fun add(block: suspend () -> Unit) {
        inbox.trySend(Turn(null, block))
    }

    /** Returns once it was done, or once it is known that it never will be. */
    suspend fun await(block: suspend () -> Unit) {
        val done = CompletableDeferred<Unit>()
        if (inbox.trySend(Turn(done, block)).isSuccess) done.await()
    }
}

/** A lost command is better than a dead player. */
internal suspend fun attempt(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
    }
}

/** Used in the player's turn, where [onEnd] is called too. */
internal class SleepTimer(
    private val scope: CoroutineScope,
    private val turns: Turns,
    private val onEnd: () -> Unit,
) {
    var sleep: Sleep? = null
        private set

    private var job: Job? = null

    fun set(timer: Sleep?) {
        job?.cancel()
        job = null
        sleep = timer
        if (timer !is Sleep.After) return
        job = scope.launch {
            delay(timer.left())
            turns.add {
                if (sleep === timer) {
                    sleep = null
                    onEnd()
                }
            }
        }
    }
}
