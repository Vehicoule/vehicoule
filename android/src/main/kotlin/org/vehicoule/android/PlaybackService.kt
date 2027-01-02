package org.vehicoule.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as Media3Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Status

private const val START_PLAYBACK = "org.vehicoule.START_PLAYBACK"

/** Media3 waits this long at most for a second press before it obeys the first. */
private const val HEADSET_PRESS_MS = 1_000L

/** A song that takes longer to open will not open. */
private const val LOADING_MS = 60_000L

internal fun needsNotification(action: String?, starting: Boolean, headset: Boolean): Boolean =
    (action == START_PLAYBACK && starting) || (isMediaButtonAction(action) && headset)

internal suspend fun stopIfStartFailed(
    state: StateFlow<PlayerState>,
    flush: suspend () -> Unit,
    ongoing: () -> Boolean,
    stop: () -> Unit,
) {
    flush()
    state.first { ongoing() || it.status != Status.LOADING }
    if (!ongoing() && !mapPlayWhenReady(state.value.status)) stop()
}

/** Connects [PlaybackService] and [HeadsetReceiver] to the application's engine. */
interface PlaybackHost {
    val sound: Media3Sound
    val player: Player

    /** A picture, by its address in an item. */
    suspend fun cover(address: String): ByteArray?

    /** Returns once the saved queue is back, or once it is known that there is none. */
    suspend fun restored()

    /** Persists unsaved state when the service stops. */
    suspend fun flush() {}
}

// The engine publishes LOADING before it opens the address.
internal suspend fun watchPlayback(context: Context) {
    // Between two songs the player holds nothing, and a sleeping phone would stop the music there.
    val awake =
        context
            .getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vehicoule:loading")
    awake.setReferenceCounted(false)
    var loading = false
    (context as PlaybackHost).player.state.collect {
        if (loading != (it.status == Status.LOADING)) {
            loading = !loading
            if (loading) awake.acquire(LOADING_MS) else awake.release()
        }
        if (mapPlayWhenReady(it.status)) PlaybackService.start(context)
    }
}

internal fun tryStartPlayback(start: () -> Boolean, pause: () -> Unit): Boolean {
    val allowed =
        try {
            start()
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
    if (!allowed) pause()
    return allowed
}

internal fun isControllerAllowed(controllerUid: Int, myUid: Int, isTrusted: Boolean): Boolean =
    controllerUid == myUid || isTrusted

/** Keeps playback alive on swipe-away while playing or starting to play; stops otherwise. */
internal fun shouldStopOnTaskRemoved(ongoing: Boolean, status: Status): Boolean =
    !ongoing || !mapPlayWhenReady(status)

internal fun hasPlayableQueue(state: PlayerState, queue: Queue): Boolean =
    queue.entries.isNotEmpty() || state.current != null

/**
 * Exposes playback to the system notification, lock screen and headset controls. The sound engine
 * lives with the application and releases audio when this service stops.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var serviceScope: CoroutineScope? = null
    private var sessionPlayer: SessionPlayer? = null
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val host = application as? PlaybackHost
        if (host == null) {
            stopSelf()
            return
        }
        isRunning = true
        setListener(
            object : MediaSessionService.Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    pauseAllPlayersAndStopSelf()
                }
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
        val player = SessionPlayer(host.sound.requirePlayerOnMain(), host.player, scope)
        sessionPlayer = player

        val openApp =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        session =
            MediaLibrarySession.Builder(this, player, SessionAccess(host, scope))
                .setSessionActivity(openApp)
                .setBitmapLoader(SessionCovers(scope, host::cover))
                .build()
                .also(::addSession)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent == null) return result
        val headset = intent.getBooleanExtra(HEADSET_START, false)
        if (!needsNotification(intent.action, starting, headset)) return result
        if (intent.action == START_PLAYBACK) starting = false
        if (isPlaybackOngoing) return result
        // A quick stop can beat Media3's controller connection and its first notification.
        val current = session ?: return result
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        Util.ensureNotificationChannel(
            getSystemService(NotificationManager::class.java),
            channel,
            getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID),
        )
        val notification =
            Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.icon)
                .setContentTitle(current.player.mediaMetadata.title)
                .setStyle(Notification.MediaStyle().setMediaSession(current.platformToken))
                .build()
        val promoted =
            tryStartPlayback(
                {
                    startForeground(
                        DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                        notification,
                    )
                    true
                },
                ::pauseAllPlayersAndStopSelf,
            )
        if (isMediaButtonAction(intent.action)) {
            if (promoted) stopUnlessPlaying(startId)
            return result
        }
        val host = application as PlaybackHost
        if (
            promoted &&
                !mapPlayWhenReady(host.player.state.value.status) &&
                !host.sound.requirePlayerOnMain().playWhenReady
        ) {
            stopSelfResult(startId)
        }
        return result
    }

    private fun stopUnlessPlaying(startId: Int) {
        val host = application as PlaybackHost
        serviceScope?.launch {
            delay(HEADSET_PRESS_MS)
            stopIfStartFailed(host.player.state, host::flush, { isPlaybackOngoing }) {
                if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val host = application as? PlaybackHost
        if (
            host == null ||
                shouldStopOnTaskRemoved(isPlaybackOngoing, host.player.state.value.status)
        ) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        isRunning = false
        starting = false
        serviceScope?.cancel()
        serviceScope = null
        session?.release()
        session = null
        sessionPlayer?.close()
        sessionPlayer = null
        // Without the service the system may silence or freeze us: give back audio now.
        (application as? PlaybackHost)?.sound?.releaseAudio()
        super.onDestroy()
    }

    private class SessionAccess(
        private val host: PlaybackHost,
        private val scope: CoroutineScope,
    ) : MediaLibrarySession.Callback {

        // System UI shares the notification controller's commands after it connects.
        private val recent =
            SessionCommands.Builder()
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN)
                .build()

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
                    .setAvailableSessionCommands(
                        if (
                            session.isMediaNotificationController(controller) ||
                                controller.packageName == "com.android.systemui"
                        )
                            recent
                        else SessionCommands.EMPTY,
                    )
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
                    val ended = state.status == Status.ENDED
                    val entry =
                        if (ended) queue.entries.firstOrNull()
                        else state.current ?: queue.entries.firstOrNull()
                    if (entry == null) {
                        future.setException(IllegalStateException("Nothing to resume"))
                        return@launch
                    }
                    val item =
                        if (isForPlayback) buildSessionMediaItem(entry)
                        else withCover(entry, host::cover)
                    val startMs = if (ended) 0L else state.clock.now().coerceAtLeast(0L)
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
        private var isRunning = false
        private var starting = false

        internal fun start(context: Context): Boolean {
            if (isRunning || starting) return true
            val host = context as PlaybackHost
            starting =
                tryStartPlayback(
                    {
                        context.startForegroundService(
                            Intent(context, PlaybackService::class.java).setAction(START_PLAYBACK),
                        ) != null
                    },
                    host.player::pause,
                )
            return starting
        }
    }
}
