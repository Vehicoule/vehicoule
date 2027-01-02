package org.vehicoule.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player as Media3Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.vehicoule.api.Creator
import org.vehicoule.api.Entry
import org.vehicoule.api.Player
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status

private const val MAX_COVER_DECODE_EDGE = 1024
private const val MAX_COVER_SOURCE_EDGE = 8192

/** In bytes: what goes to another process in one piece has to stay well under 1 MB. */
private const val MAX_SENT_COVER = 500_000

internal fun formatCreators(creators: List<Creator>): String? =
    creators.mapNotNull { it.name.takeIf(String::isNotBlank) }.joinToString(", ").ifEmpty { null }

internal fun mapPlaybackState(status: Status, hasCurrent: Boolean, idle: Boolean): Int {
    // System UI asks for recent metadata only while the player is idle.
    if (!hasCurrent || (idle && !mapPlayWhenReady(status))) return Media3Player.STATE_IDLE
    return when (status) {
        Status.STOPPED -> Media3Player.STATE_IDLE
        Status.LOADING -> Media3Player.STATE_BUFFERING
        Status.PLAYING,
        Status.PAUSED -> Media3Player.STATE_READY
        Status.ENDED -> Media3Player.STATE_ENDED
    }
}

internal fun mapPlayWhenReady(status: Status): Boolean =
    status == Status.PLAYING || status == Status.LOADING

internal fun mapRepeatMode(repeat: Repeat): Int =
    when (repeat) {
        Repeat.OFF -> Media3Player.REPEAT_MODE_OFF
        Repeat.ALL -> Media3Player.REPEAT_MODE_ALL
        Repeat.ONE -> Media3Player.REPEAT_MODE_ONE
    }

internal fun availableCommandIds(hasQueue: Boolean): Set<Int> {
    val commands =
        linkedSetOf(
            Media3Player.COMMAND_PLAY_PAUSE,
            Media3Player.COMMAND_STOP,
            Media3Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Media3Player.COMMAND_GET_TIMELINE,
            Media3Player.COMMAND_GET_METADATA,
            Media3Player.COMMAND_GET_AUDIO_ATTRIBUTES,
        )
    if (!hasQueue) {
        // Media3 checks this on the player before requesting playback resumption.
        commands += Media3Player.COMMAND_SET_MEDIA_ITEM
    } else {
        commands += Media3Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM
        commands += Media3Player.COMMAND_SEEK_TO_PREVIOUS
        commands += Media3Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        commands += Media3Player.COMMAND_SEEK_TO_NEXT
        commands += Media3Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
    }
    return commands
}

internal fun isSupportedImageMimeType(mimeType: String): Boolean =
    when (mimeType.lowercase()) {
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp" -> true
        else -> false
    }

internal fun computeSampleSize(width: Int, height: Int, maxEdge: Int = MAX_COVER_DECODE_EDGE): Int {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
    var sample = 1
    while (width / (sample * 2) >= maxEdge || height / (sample * 2) >= maxEdge) {
        sample *= 2
    }
    return sample
}

internal fun buildSessionMetadata(entry: Entry): MediaMetadata {
    val item = entry.item
    return MediaMetadata.Builder()
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setTitle(item.title)
        .setArtist(formatCreators(item.creators))
        .setAlbumTitle(item.parent?.title)
        // [SessionCovers] reads it. Whoever the session lets in sees it, as they see the title.
        .setArtworkUri(item.cover?.large?.let(Uri::parse))
        .build()
}

internal fun buildSessionMediaItem(entry: Entry): MediaItem =
    MediaItem.Builder()
        .setMediaId(entry.id.value)
        .setMediaMetadata(buildSessionMetadata(entry))
        .build()

/** The system's card after a restart has no one to read the cover: it goes with the item. */
internal suspend fun withCover(
    entry: Entry,
    cover: suspend (address: String) -> ByteArray?,
): MediaItem {
    val item = buildSessionMediaItem(entry)
    val bytes =
        entry.item.cover?.large?.let { cover(it) }?.takeIf { it.size <= MAX_SENT_COVER }
            ?: return item
    val metadata =
        item.mediaMetadata
            .buildUpon()
            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            .build()
    return item.buildUpon().setMediaMetadata(metadata).build()
}

/**
 * What Media3's [androidx.media3.session.MediaSession] sees: state and metadata come from [engine],
 * and every transport command routes to [engine] rather than mutating ExoPlayer directly.
 */
@OptIn(UnstableApi::class)
class SessionPlayer
private constructor(
    private val detachable: DetachablePlayer,
    private val engine: Player,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean,
) : ForwardingSimpleBasePlayer(detachable) {

    constructor(
        exo: Media3Player,
        engine: Player,
        scope: CoroutineScope? = null,
    ) : this(
        detachable = DetachablePlayer(exo),
        engine = engine,
        scope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        ownsScope = scope == null,
    )

    private val observeJob: Job = scope.launch {
        merge(engine.state, engine.queue).collect { invalidateState() }
    }

    /** Stops observing [engine] and detaches the forwarding listener from ExoPlayer. */
    fun close() {
        observeJob.cancel()
        detachable.detachAll()
        if (ownsScope) scope.cancel()
    }

    override fun getState(): State {
        val base = super.getState()
        val engineState = engine.state.value
        val current = engineState.current
        val hasQueue = engine.queue.value.entries.isNotEmpty() || current != null
        val playbackState =
            mapPlaybackState(
                engineState.status,
                current != null,
                base.playbackState == Media3Player.STATE_IDLE,
            )
        val commands =
            Media3Player.Commands.Builder()
                .addAll(*availableCommandIds(hasQueue).toIntArray())
                .build()

        val builder =
            base
                .buildUpon()
                .setAvailableCommands(commands)
                .setPlaybackState(playbackState)
                .setPlayWhenReady(
                    mapPlayWhenReady(engineState.status),
                    Media3Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
                )
                .setPlaybackSuppressionReason(Media3Player.PLAYBACK_SUPPRESSION_REASON_NONE)
                .setIsLoading(playbackState == Media3Player.STATE_BUFFERING)
                .setPlayerError(null)
                .setRepeatMode(mapRepeatMode(engineState.repeat))
                .setShuffleModeEnabled(engineState.shuffled)
                .setCurrentAd(C.INDEX_UNSET, C.INDEX_UNSET)
                .setContentPositionMs { engine.state.value.clock.now().coerceAtLeast(0L) }

        if (current != null) {
            val metadata = buildSessionMetadata(current)
            val mediaItem =
                MediaItem.Builder().setMediaId(current.id.value).setMediaMetadata(metadata).build()
            val durationMs = engineState.durationMs ?: current.item.durationMs
            val durationUs =
                if (durationMs != null && durationMs > 0L) durationMs * 1000L else C.TIME_UNSET
            val itemData =
                MediaItemData.Builder(current.id.value)
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(metadata)
                    .setDurationUs(durationUs)
                    .setIsSeekable(durationUs != C.TIME_UNSET)
                    .build()
            builder
                .setPlaylist(listOf(itemData))
                .setCurrentMediaItemIndex(0)
                .setPlaylistMetadata(metadata)
        } else {
            builder
                .setPlaylist(emptyList())
                .setCurrentMediaItemIndex(C.INDEX_UNSET)
                .setPlaylistMetadata(MediaMetadata.EMPTY)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) engine.resume() else engine.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        engine.stop()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when (seekCommand) {
            Media3Player.COMMAND_SEEK_TO_NEXT,
            Media3Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.next()
            Media3Player.COMMAND_SEEK_TO_PREVIOUS,
            Media3Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.previous()
            Media3Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> {
                if (positionMs != C.TIME_UNSET) engine.seek(positionMs.coerceAtLeast(0L))
            }
            else -> Unit
        }
        return Futures.immediateVoidFuture()
    }

    // Media3 hands our own restored item back. Only engine.resume() may load it.
    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    /**
     * Tracks listeners added by [ForwardingSimpleBasePlayer] so [close] can detach them when the
     * service stops while ExoPlayer keeps living with the application.
     */
    private class DetachablePlayer(wrapped: Media3Player) : ForwardingPlayer(wrapped) {
        private val listeners = mutableListOf<Media3Player.Listener>()

        override fun addListener(listener: Media3Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun removeListener(listener: Media3Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }

        fun detachAll() {
            for (listener in listeners.toList()) super.removeListener(listener)
            listeners.clear()
        }
    }
}

/** For ten minutes, as what plays waits for the network. */
internal suspend fun patiently(read: suspend () -> ByteArray?): ByteArray? {
    var pause = 5.seconds
    repeat(12) {
        read()?.let {
            return it
        }
        delay(pause)
        pause = minOf(pause * 2, 1.minutes)
    }
    return null
}

/** The covers of the system's card, read by the app itself: [read] only asks allowed hosts. */
@OptIn(UnstableApi::class)
internal class SessionCovers(
    private val scope: CoroutineScope,
    private val read: suspend (address: String) -> ByteArray?,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = isSupportedImageMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = later { decode(data) }

    private var asked: Uri? = null
    private var cover: ListenableFuture<Bitmap>? = null

    /**
     * Media3 remembers one that failed for as long as the tracks have the same: this one waits for
     * it instead. The card and the notification each ask, and share it.
     */
    @Synchronized
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        cover?.let { if (uri == asked) return it }
        val _ = cover?.cancel(false)
        asked = uri
        return later {
            decode(patiently { read("$uri") } ?: throw FileNotFoundException("No cover"))
        }
            .also { cover = it }
    }

    private fun later(block: suspend () -> Bitmap): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val job =
            scope.launch(Dispatchers.Default) {
                try {
                    future.set(block())
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (e: Exception) {
                    future.setException(e)
                }
            }
        future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return future
    }

    private fun decode(data: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (minOf(width, height) <= 0 || maxOf(width, height) > MAX_COVER_SOURCE_EDGE)
            throw IOException("Unsupported cover dimensions: ${width}x$height")
        val options =
            BitmapFactory.Options().apply { inSampleSize = computeSampleSize(width, height) }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
            ?: throw IOException("Could not decode cover image")
    }
}
