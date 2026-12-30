package org.vehicoule.android

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val HEADSET_START = "org.vehicoule.HEADSET_START"
private const val RESTORE_TIMEOUT_MS = 8_000L

internal fun isMediaButtonAction(action: String?): Boolean = action == Intent.ACTION_MEDIA_BUTTON

internal suspend fun canResume(
    timeoutMs: Long,
    restore: suspend () -> Unit,
    hasQueue: () -> Boolean,
): Boolean {
    withTimeoutOrNull(timeoutMs) { restore() } ?: return false
    return hasQueue()
}

/**
 * Handles headset media buttons while the app process is dead. Restores the saved queue first and
 * only starts [PlaybackService] when there is something to play, because a foreground service that
 * does not play within seconds crashes the app.
 */
@OptIn(UnstableApi::class)
class HeadsetReceiver : MediaButtonReceiver() {

    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        intent.putExtra(HEADSET_START, true)
        return true
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (!isMediaButtonAction(intent?.action)) return
        val host = context.applicationContext as? PlaybackHost ?: return
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            try {
                if (
                    canResume(RESTORE_TIMEOUT_MS, host::restored) {
                        hasPlayableQueue(host.player.state.value, host.player.queue.value)
                    }
                ) {
                    handleIntentAndMaybeStartTheService(context, intent)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Do not start the service if restoration failed.
            } finally {
                scope.cancel()
                pending.finish()
            }
        }
    }
}
