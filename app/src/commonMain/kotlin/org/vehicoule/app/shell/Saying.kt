package org.vehicoule.app.shell

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Says what was done, one thing at a time. The official [host] makes the next one wait for the one
 * before: here the last thing done takes its place, because it is the one that counts.
 */
internal class Saying {
    val host = SnackbarHostState()
    private var shown: Deferred<SnackbarResult>? = null

    /** Whether [then], what is offered with it, was touched. */
    suspend fun say(what: String, then: String?): Boolean = coroutineScope {
        // Several may wait here for the same one.
        while (shown?.isActive == true) shown?.cancelAndJoin()
        val time = if (then == null) SnackbarDuration.Short else SnackbarDuration.Long
        val mine = async { host.showSnackbar(what, then, duration = time) }
        shown = mine
        try {
            mine.await() == SnackbarResult.ActionPerformed
        } catch (_: CancellationException) {
            // Another one took its place, unless it is the app that closes.
            currentCoroutineContext().ensureActive()
            false
        }
    }
}
