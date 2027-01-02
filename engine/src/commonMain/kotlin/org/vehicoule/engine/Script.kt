package org.vehicoule.engine

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** What a plugin may use up. */
internal class Limits(
    val memoryBytes: Long = 32L * 1024 * 1024,
    val stackBytes: Long = 512L * 1024,
    /** Without asking anything to the app. */
    val computeMs: Long = 2_000,
    /** From start to end, waiting included. */
    val totalMs: Long = 30_000,
)

/** The script threw what only the app or the system may throw. */
internal class ScriptFailed(cause: Throwable) : Exception(cause)

/** The script went over [Limits.computeMs] or [Limits.totalMs]. */
internal class ScriptTooLong : Exception()

/**
 * A fresh JavaScript engine that reaches nothing but the functions given with [function].
 *
 * A built-in that loops in C hears no interrupt. The caller then leaves without it, and
 * [onStopping] reports whether the deadline expired. [onStopped] says whether the thread was lost,
 * and says so again when one that was only cancelled ends after all.
 */
internal suspend fun <T> withScript(
    limits: Limits = Limits(),
    onStopping: (timedOut: Boolean) -> Unit = {},
    onStopped: (stuck: Boolean) -> Unit = {},
    block: suspend Script.() -> T,
): T {
    // A script that fails must not stop the others here: [onStopped] is always said.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val timeUp = CompletableDeferred<Unit>()
    val run = scope.async {
        val js = QuickJs.create(Dispatchers.IO)
        try {
            js.memoryLimit = limits.memoryBytes
            js.maxStackSize = limits.stackBytes
            Script(js, limits, timeUp).block()
        } finally {
            js.close()
        }
    }
    // [Script.limited] ends first, unless the script is stuck.
    val stuck = scope.launch {
        withTimeoutOrNull(limits.totalMs) { timeUp.await() }
        timeUp.complete(Unit)
        delay(STUCK_MS)
    }
    try {
        return select {
            run.onAwait { it }
            stuck.onJoin { throw ScriptTooLong() }
        }
    } finally {
        stuck.cancel()
        if (!run.isCompleted) {
            // Also when the caller leaves between the limit and [STUCK_MS].
            val timedOut = timeUp.isCompleted
            onStopping(timedOut)
            run.cancel()
            scope.launch {
                withTimeoutOrNull(STUCK_MS) { run.join() }
                val lost = !run.isCompleted
                onStopped(lost)
                if (!lost || timedOut) return@launch
                run.join()
                onStopped(false)
            }
        }
    }
}

private const val STUCK_MS = 500L

internal class Script(
    val js: QuickJs,
    private val limits: Limits,
    /** Completed when a limit is passed, whether the script hears it or not. */
    private val timeUp: CompletableDeferred<Unit>,
) {
    /** Answers still expected from the app. */
    private val waiting = MutableStateFlow(0)

    fun function(name: String, answer: suspend (List<Any?>) -> Any?) =
        js.asyncFunction(name) { args ->
            waiting.update { it + 1 }
            try {
                answer(args.toList())
            } finally {
                waiting.update { it - 1 }
            }
        }

    /** QuickJS has a time limit too, but it counts the network as computing. */
    suspend inline fun <reified T> run(code: String): T = limited { js.evaluate<T>(code) }

    suspend fun <T> limited(evaluate: suspend () -> T): T = coroutineScope {
        val result = async {
            try {
                evaluate()
            } catch (e: Throwable) {
                // A script chooses the class of what it throws: an [Error] would close the app, and
                // a cancellation would end the caller without a word.
                ensureActive()
                throw if (e is Exception && e !is CancellationException) e else ScriptFailed(e)
            }
        }
        fun stop() {
            result.cancel(TooLong())
            timeUp.complete(Unit)
        }
        // Cancelling interrupts the script, even in an endless loop.
        launch(Dispatchers.Default) {
            delay(limits.totalMs)
            stop()
        }
        launch(Dispatchers.Default) {
            waiting.collectLatest {
                if (it == 0) {
                    delay(limits.computeMs)
                    stop()
                }
            }
        }
        try {
            result.await()
        } catch (e: TooLong) {
            throw ScriptTooLong()
        } finally {
            coroutineContext.cancelChildren()
        }
    }

    private class TooLong : kotlinx.coroutines.CancellationException("the script took too long")
}
