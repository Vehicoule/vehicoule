package org.vehicoule.android

import android.app.PendingIntent
import android.content.Intent
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as Media3Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Status

/** Connects [PlaybackService] and [HeadsetReceiver] to the application's engine. */
interface PlaybackHost {
    val sound: Media3Sound
    val player: Player
    val coversDir: File

    /** Returns once the saved queue is back, or once it is known that there is none. */
    suspend fun restored()

    /** Persists unsaved state when the service stops. */
    suspend fun flush() {}
}

internal fun isControllerAllowed(controllerUid: Int, myUid: Int, isTrusted: Boolean): Boolean =
    controllerUid == myUid || isTrusted

/** Keeps playback alive on swipe-away while playing or starting to play; stops otherwise. */
internal fun shouldStopOnTaskRemoved(status: Status): Boolean =
    status != Status.PLAYING && status != Status.LOADING

internal fun hasPlayableQueue(state: PlayerState, queue: Queue): Boolean =
    queue.entries.isNotEmpty() || state.current != null

/**
 * Exposes playback to the system notification, lock screen and headset controls. The sound engine
 * lives with the application and releases audio when this service stops.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var serviceScope: CoroutineScope? = null
    private var sessionPlayer: SessionPlayer? = null
    private var coverLoader: LocalCoverBitmapLoader? = null
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val host = application as? PlaybackHost
        if (host == null) {
            stopSelf()
            return
        }
        isRunning = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
        val player =
            SessionPlayer(host.sound.requirePlayerOnMain(), host.player, host.coversDir, scope)
        sessionPlayer = player
        val loader = LocalCoverBitmapLoader(host.coversDir)
        coverLoader = loader

        val openApp =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        session =
            MediaSession.Builder(this, player)
                .setSessionActivity(openApp)
                .setBitmapLoader(CacheBitmapLoader(loader))
                .setCallback(SessionAccess(host, scope))
                .build()
                .also(::addSession)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val host = application as? PlaybackHost
        if (host == null || shouldStopOnTaskRemoved(host.player.state.value.status)) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope?.cancel()
        serviceScope = null
        session?.release()
        session = null
        sessionPlayer?.close()
        sessionPlayer = null
        coverLoader?.close()
        coverLoader = null
        // Without the service the system may silence or freeze us: give back audio now.
        (application as? PlaybackHost)?.sound?.releaseAudio()
        super.onDestroy()
    }

    private class SessionAccess(
        private val host: PlaybackHost,
        private val scope: CoroutineScope,
    ) : MediaSession.Callback {

        private val allowedCommands =
            Media3Player.Commands.Builder()
                .addAll(*availableCommandIds(hasQueue = true).toIntArray())
                .build()

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            if (isControllerAllowed(controller.uid, Process.myUid(), controller.isTrusted)) {
                MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                    .setAvailablePlayerCommands(allowedCommands)
                    .setAvailableSessionCommands(SessionCommands.EMPTY)
                    .build()
            } else {
                MediaSession.ConnectionResult.reject()
            }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> =
            Futures.immediateFailedFuture(UnsupportedOperationException("External items refused"))

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            Futures.immediateFailedFuture(UnsupportedOperationException("External items refused"))

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                try {
                    host.restored()
                    val state = host.player.state.value
                    val queue = host.player.queue.value
                    val entry = state.current ?: queue.entries.firstOrNull()
                    if (!hasPlayableQueue(state, queue) || entry == null) {
                        future.setException(IllegalStateException("Nothing to resume"))
                        return@launch
                    }
                    val item = buildSessionMediaItem(entry, host.coversDir)
                    val startMs = state.clock.now().coerceAtLeast(0L)
                    future.set(MediaSession.MediaItemsWithStartPosition(listOf(item), 0, startMs))
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (e: Exception) {
                    future.setException(e)
                }
            }
            return future
        }
    }

    companion object {
        @Volatile internal var isRunning: Boolean = false
    }
}
