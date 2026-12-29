package org.vehicoule.engine

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What a plugin may use up. */
internal class Limits(
    val memoryBytes: Long = 16L * 1024 * 1024,
    val stackBytes: Long = 512L * 1024,
    /** Without asking anything to the app. */
    val computeMs: Long = 2_000,
    /** From start to end, waiting included. */
    val totalMs: Long = 30_000,
)

/** The script went over [Limits.computeMs] or [Limits.totalMs]. */
internal class ScriptTooLong : Exception()

/**
 * A fresh JavaScript engine that reaches nothing but the functions given with [function].
 *
 * A built-in that loops in C hears no interrupt. The caller then leaves without it, and [onStuck]
 * says that a thread is lost until the app restarts.
 */
internal suspend fun <T> withScript(
    limits: Limits = Limits(),
    onStuck: () -> Unit = {},
    block: suspend Script.() -> T,
): T {
    val scope = CoroutineScope(Dispatchers.IO)
    val run = scope.async {
        val js = QuickJs.create(Dispatchers.IO)
        try {
            js.memoryLimit = limits.memoryBytes
            js.maxStackSize = limits.stackBytes
            Script(js, limits).block()
        } finally {
            js.close()
        }
    }
    try {
        // [Script.limited] ends first, unless the script is stuck.
        return withTimeoutOrNull(limits.totalMs + STUCK_MS) { Result.success(run.await()) }
            ?.getOrThrow() ?: throw ScriptTooLong()
    } finally {
        run.cancel()
        scope.launch {
            delay(STUCK_MS)
            if (!run.isCompleted) onStuck()
        }
    }
}

private const val STUCK_MS = 500L

internal class Script(val js: QuickJs, private val limits: Limits) {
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
        val result = async { evaluate() }
        // Cancelling interrupts the script, even in an endless loop.
        launch(Dispatchers.Default) {
            delay(limits.totalMs)
            result.cancel(TooLong())
        }
        launch(Dispatchers.Default) {
            waiting.collectLatest {
                if (it == 0) {
                    delay(limits.computeMs)
                    result.cancel(TooLong())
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
