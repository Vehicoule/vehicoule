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
import com.google.common.util.concurrent.SettableFuture
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Entry
import org.vehicoule.api.Player
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status

private const val COVER_PREFIX = "cover:"
private const val MAX_COVER_DECODE_EDGE = 1024
private const val MAX_COVER_SOURCE_EDGE = 8192

internal fun coverNameOf(address: String?): String? {
    if (address == null || !address.startsWith(COVER_PREFIX)) return null
    val name = address.substring(COVER_PREFIX.length)
    if (name.isEmpty()) return null
    if ('/' in name || '\\' in name || '\u0000' in name || ".." in name) return null
    return name
}

/** Resolves `cover:<name>` to `<name>.jpg` inside [coversDir]. Never resolves network URLs. */
internal fun resolveCoverFile(cover: Cover?, coversDir: File): File? {
    val name = coverNameOf(cover?.large) ?: coverNameOf(cover?.small) ?: return null
    val file = File(coversDir, "$name.jpg")
    val canonicalDir = runCatching { coversDir.canonicalFile }.getOrNull() ?: return null
    val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return null
    if (canonicalFile.parentFile != canonicalDir) return null
    return if (canonicalFile.isFile) canonicalFile else null
}

internal fun isFileInsideDir(file: File, dir: File): Boolean {
    val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return false
    val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
    val dirPath = canonicalDir.path.trimEnd(File.separatorChar) + File.separatorChar
    return canonicalFile.path.startsWith(dirPath) && canonicalFile.isFile
}

internal fun formatCreators(creators: List<Creator>): String? =
    creators.mapNotNull { it.name.takeIf(String::isNotBlank) }.joinToString(", ").ifEmpty { null }

internal fun mapPlaybackState(status: Status, hasCurrent: Boolean): Int {
    if (!hasCurrent) return Media3Player.STATE_IDLE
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
            Media3Player.COMMAND_STOP,
            Media3Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Media3Player.COMMAND_GET_TIMELINE,
            Media3Player.COMMAND_GET_METADATA,
            Media3Player.COMMAND_GET_AUDIO_ATTRIBUTES,
        )
    if (hasQueue) {
        commands += Media3Player.COMMAND_PLAY_PAUSE
        commands += Media3Player.COMMAND_PREPARE
        commands += Media3Player.COMMAND_SEEK_TO_DEFAULT_POSITION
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

internal fun buildSessionMetadata(entry: Entry, coversDir: File): MediaMetadata {
    val item = entry.item
    val builder =
        MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(formatCreators(item.creators))
            .setAlbumTitle(item.parent?.title)
    resolveCoverFile(item.cover, coversDir)?.let { file ->
        builder.setArtworkUri(Uri.fromFile(file))
    }
    return builder.build()
}

internal fun buildSessionMediaItem(entry: Entry, coversDir: File): MediaItem =
    MediaItem.Builder()
        .setMediaId(entry.id.value)
        .setMediaMetadata(buildSessionMetadata(entry, coversDir))
        .build()

/**
 * What Media3's [androidx.media3.session.MediaSession] sees: state and metadata come from [engine],
 * and every transport command routes to [engine] rather than mutating ExoPlayer directly.
 */
@OptIn(UnstableApi::class)
class SessionPlayer
private constructor(
    private val detachable: DetachablePlayer,
    private val engine: Player,
    private val coversDir: File,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean,
) : ForwardingSimpleBasePlayer(detachable) {

    constructor(
        exo: Media3Player,
        engine: Player,
        coversDir: File,
        scope: CoroutineScope? = null,
    ) : this(
        detachable = DetachablePlayer(exo),
        engine = engine,
        coversDir = coversDir,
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
        val playbackState = mapPlaybackState(engineState.status, current != null)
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
            val metadata = buildSessionMetadata(current, coversDir)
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

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        engine.stop()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> =
        Futures.immediateVoidFuture()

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
            Media3Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> engine.seek(0L)
            Media3Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> {
                if (positionMs != C.TIME_UNSET) engine.seek(positionMs.coerceAtLeast(0L))
            }
            else -> Unit
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleMoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
        newIndex: Int,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> =
        Futures.immediateVoidFuture()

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

/**
 * Decodes local cover files inside [coversDir] only, refusing `http(s):` or any path outside
 * [coversDir] so MediaSession never performs network I/O outside our `Http`.
 */
@OptIn(UnstableApi::class)
internal class LocalCoverBitmapLoader(private val coversDir: File) : BitmapLoader {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "vehicoule-session-cover").apply { isDaemon = true }
    }

    override fun supportsMimeType(mimeType: String): Boolean = isSupportedImageMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = submitDecode {
        decodeBoundedBytes(data)
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (!uri.scheme.equals("file", ignoreCase = true)) {
            return Futures.immediateFailedFuture(
                UnsupportedOperationException("Only local cover files are loaded"),
            )
        }
        val path =
            uri.path
                ?: return Futures.immediateFailedFuture(FileNotFoundException("Missing cover path"))
        val file = File(path)
        if (!isFileInsideDir(file, coversDir)) {
            return Futures.immediateFailedFuture(FileNotFoundException("Cover not found"))
        }
        return submitDecode { decodeBoundedFile(file) }
    }

    fun close() {
        executor.shutdownNow()
    }

    private fun submitDecode(block: () -> Bitmap): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        try {
            executor.execute {
                try {
                    future.set(block())
                } catch (e: Throwable) {
                    future.setException(e)
                }
            }
        } catch (e: RuntimeException) {
            future.setException(e)
        }
        return future
    }

    private fun decodeBoundedBytes(data: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val options = optionsForBounds(bounds)
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
            ?: throw IOException("Could not decode cover image")
    }

    private fun decodeBoundedFile(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val options = optionsForBounds(bounds)
        return BitmapFactory.decodeFile(file.path, options)
            ?: throw IOException("Could not decode cover file")
    }

    private fun optionsForBounds(bounds: BitmapFactory.Options): BitmapFactory.Options {
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > MAX_COVER_SOURCE_EDGE || h > MAX_COVER_SOURCE_EDGE) {
            throw IOException("Unsupported cover dimensions: ${w}x${h}")
        }
        return BitmapFactory.Options().apply { inSampleSize = computeSampleSize(w, h) }
    }
}
