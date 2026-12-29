package org.vehicoule.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.amr.AmrExtractor
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.Ac3Extractor
import androidx.media3.extractor.ts.Ac4Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.MalformedURLException
import java.net.URISyntaxException
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

private const val POSITION_TICK_MS = 500L

internal data class FailureInfo(val problem: Problem, val expired: Boolean = false)

internal fun parseLoadId(mediaId: String?): Long? = mediaId?.toLongOrNull()

internal fun mapHttpStatusError(status: Int): FailureInfo =
    when (status) {
        401,
        403,
        410 -> FailureInfo(Problem.UNAVAILABLE, expired = true)
        429 -> FailureInfo(Problem.TOO_MANY_REQUESTS)
        404 -> FailureInfo(Problem.NOT_FOUND)
        else -> FailureInfo(Problem.UNAVAILABLE)
    }

internal fun mapPlaybackErrorCode(errorCode: Int): FailureInfo =
    when (errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> FailureInfo(Problem.NOT_FOUND)
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> FailureInfo(Problem.OFFLINE)
        else -> FailureInfo(Problem.UNAVAILABLE)
    }

@OptIn(UnstableApi::class)
internal fun mapPlaybackError(error: Throwable): FailureInfo {
    val chain = generateSequence(error) { it.cause }.toList()
    for (cause in chain) {
        when (cause) {
            is InvalidResponseCodeException -> return mapHttpStatusError(cause.responseCode)
            is HttpStatusIoException -> return mapHttpStatusError(cause.status)
            is HttpFailed ->
                return when (cause.reason) {
                    HttpFailed.Reason.OFFLINE -> FailureInfo(Problem.OFFLINE)
                    HttpFailed.Reason.BLOCKED -> FailureInfo(Problem.UNAVAILABLE, expired = true)
                    else -> FailureInfo(Problem.UNAVAILABLE)
                }
            is DisallowedSchemeException,
            is MalformedURLException,
            is URISyntaxException -> return FailureInfo(Problem.UNAVAILABLE, expired = true)
            is FileNotFoundException,
            is NoSuchFileException -> return FailureInfo(Problem.NOT_FOUND)
        }
    }
    return chain
        .firstNotNullOfOrNull { (it as? PlaybackException)?.errorCode }
        ?.let(::mapPlaybackErrorCode) ?: FailureInfo(Problem.UNAVAILABLE)
}

@OptIn(UnstableApi::class)
internal fun isRetryableLoadError(error: Throwable): Boolean =
    generateSequence(error) { it.cause }
        .none { cause ->
            when (cause) {
                is InvalidResponseCodeException -> cause.responseCode in 400..499
                is HttpStatusIoException -> cause.status in 400..499
                is HttpFailed ->
                    cause.reason == HttpFailed.Reason.OFFLINE ||
                        cause.reason == HttpFailed.Reason.BLOCKED
                is DisallowedSchemeException,
                is InvalidRangeException,
                is MalformedURLException,
                is URISyntaxException,
                is FileNotFoundException,
                is NoSuchFileException -> true
                is DataSourceException -> DataSourceException.isCausedByPositionOutOfRange(cause)
                else -> false
            }
        }

/**
 * [Sound] backed by a single audio-only [ExoPlayer]. Commands from any thread are applied in order
 * on [scope] (main thread); ExoPlayer holds only the current item and optionally the prepared next.
 */
@OptIn(UnstableApi::class)
class Media3Sound(context: Context, private val scope: CoroutineScope) : Sound {

    private val appContext = context.applicationContext
    private val registry = MediaRegistry()
    private val _events = MutableSharedFlow<SoundEvent>(extraBufferCapacity = 512)
    override val events: Flow<SoundEvent> = _events.asSharedFlow()

    // Unbounded FIFO channel keeps exact call ordering across main and background callers.
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)

    // Main thread only below this line.
    private var exo: ExoPlayer? = null
    private var currentLoad: Long? = null
    private var preparedLoad: Long? = null
    private var currentSeek = 0L
    private var hasStartedPlaying = false
    private var lastReportedDurationMs: Long? = null
    private var tickerJob: Job? = null

    init {
        scope.launch { for (command in commands) command() }
    }

    /** Returns the single ExoPlayer; must be called on the main thread. */
    internal fun requirePlayerOnMain(): ExoPlayer =
        exo
            ?: buildAudioExoPlayer(appContext, registry).also { player ->
                val listeners = Listeners()
                player.addListener(listeners)
                player.addAnalyticsListener(listeners)
                exo = player
            }

    /** Gives back audio focus, decoder and wake locks when the service stops. */
    internal fun releaseAudio() {
        commands.trySend {
            stopTicker()
            exo?.run {
                pause()
                stop()
            }
        }
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        commands.trySend {
            val player = requirePlayerOnMain()
            stopTicker()
            registry.clear()
            resetTrackState(load)
            val item = buildMediaItem(load, media)
            if (play) ensureServiceStarted()
            player.playWhenReady = play
            player.setMediaItem(item, startMs.coerceAtLeast(0L))
            player.prepare()
        }
    }

    override fun prepare(load: Long, media: Media?) {
        commands.trySend {
            val player = requirePlayerOnMain()
            clearPrepared(player)
            if (media == null || currentLoad == null || player.mediaItemCount == 0) return@trySend
            preparedLoad = load
            player.addMediaItem(buildMediaItem(load, media))
        }
    }

    override fun play() {
        commands.trySend {
            val player = requirePlayerOnMain()
            if (currentLoad == null) return@trySend
            ensureServiceStarted()
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }

    override fun pause() {
        commands.trySend { exo?.pause() }
    }

    override fun seek(seek: Long, positionMs: Long) {
        commands.trySend {
            val player = exo ?: return@trySend
            if (currentLoad == null) return@trySend
            currentSeek = seek
            player.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    override fun stop() {
        commands.trySend {
            stopTicker()
            registry.clear()
            resetTrackState(null)
            exo?.run {
                playWhenReady = false
                stop()
                clearMediaItems()
            }
        }
    }

    private fun resetTrackState(load: Long?, playing: Boolean = false) {
        currentLoad = load
        preparedLoad = null
        currentSeek = 0L
        hasStartedPlaying = playing
        lastReportedDurationMs = null
    }

    private fun buildMediaItem(load: Long, media: Media): MediaItem {
        val uri =
            when {
                media.http != null -> {
                    registry.register(load, media)
                    internalMediaUri(load).toUri()
                }
                media.location.startsWith("/") -> Uri.fromFile(File(media.location))
                else -> media.location.toUri()
            }
        val builder = MediaItem.Builder().setMediaId(load.toString()).setTag(load).setUri(uri)
        media.mime?.takeIf { it.isNotBlank() }?.let(builder::setMimeType)
        return builder.build()
    }

    private fun clearPrepared(player: ExoPlayer) {
        preparedLoad?.let(registry::unregister)
        preparedLoad = null
        val next = player.currentMediaItemIndex + 1
        if (next in 1 until player.mediaItemCount)
            player.removeMediaItems(next, player.mediaItemCount)
    }

    private fun ensureServiceStarted() {
        if (PlaybackService.isRunning) return
        try {
            appContext.startService(Intent(appContext, PlaybackService::class.java))
        } catch (_: IllegalStateException) {}
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (true) {
                delay(POSITION_TICK_MS)
                val player = exo ?: break
                if (!player.isPlaying) break
                val load = player.currentItemLoad() ?: break
                emitMoved(load, player.currentPosition, playing = true)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun reportDurationIfKnown(player: ExoPlayer, load: Long) {
        val duration = player.duration
        if (duration != C.TIME_UNSET && duration > 0L && duration != lastReportedDurationMs) {
            lastReportedDurationMs = duration
            _events.tryEmit(SoundEvent.Length(load, duration))
        }
    }

    private fun emitMoved(load: Long, positionMs: Long, playing: Boolean) {
        _events.tryEmit(SoundEvent.Moved(load, currentSeek, positionMs.coerceAtLeast(0L), playing))
    }

    private inner class Listeners : Player.Listener, AnalyticsListener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = exo ?: return
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val nextLoad = mediaItem?.loadId() ?: return
            if (nextLoad != preparedLoad) return

            currentLoad?.let(registry::unregister)
            val index = player.currentMediaItemIndex
            if (index > 0) player.removeMediaItems(0, index)
            resetTrackState(nextLoad, playing = player.isPlaying)

            _events.tryEmit(SoundEvent.Started(nextLoad))
            reportDurationIfKnown(player, nextLoad)
            emitMoved(nextLoad, player.currentPosition, player.isPlaying)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = exo ?: return
            val load = player.currentItemLoad() ?: return
            if (isPlaying) {
                hasStartedPlaying = true
                ensureServiceStarted()
                startTicker()
                reportDurationIfKnown(player, load)
                emitMoved(load, player.currentPosition, playing = true)
            } else {
                stopTicker()
                // Buffering, ended and idle emit their own transitions, not pauses.
                if (player.playbackState == Player.STATE_READY) {
                    emitMoved(load, player.currentPosition, playing = false)
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exo ?: return
            val load = player.currentItemLoad() ?: return
            reportDurationIfKnown(player, load)
            when (playbackState) {
                Player.STATE_BUFFERING ->
                    if (hasStartedPlaying && player.playWhenReady) {
                        stopTicker()
                        _events.tryEmit(SoundEvent.Stalled(load))
                    }
                Player.STATE_READY ->
                    if (!player.isPlaying) emitMoved(load, player.currentPosition, playing = false)
                Player.STATE_ENDED -> {
                    stopTicker()
                    _events.tryEmit(SoundEvent.Ended(load, currentSeek))
                }
                else -> Unit
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val player = exo ?: return
            when (reason) {
                Player.DISCONTINUITY_REASON_SEEK,
                Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
                Player.DISCONTINUITY_REASON_INTERNAL -> {
                    // A seek while playing buffers first. That is no pause: `Moved` follows.
                    if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
                        return
                    val load = newPosition.mediaItem?.loadId() ?: player.currentItemLoad() ?: return
                    emitMoved(load, newPosition.positionMs, player.isPlaying)
                }
                else -> Unit
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val player = exo ?: return
            player.currentItemLoad()?.let { reportDurationIfKnown(player, it) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = exo ?: return
            val failedLoad = loadIdForError(player, error) ?: return
            val info = mapPlaybackError(error)
            if (failedLoad == preparedLoad && failedLoad != currentLoad) clearPrepared(player)
            else stopTicker()
            _events.tryEmit(SoundEvent.Failed(failedLoad, info.problem, info.expired))
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            // In Media3, wasCanceled is true when LoadErrorHandlingPolicy gave up retrying.
            if (!wasCanceled) return
            val player = exo ?: return
            val failedLoad = loadIdAt(eventTime.timeline, eventTime.windowIndex) ?: return
            if (failedLoad != preparedLoad || failedLoad == currentLoad) return
            clearPrepared(player)
            val info = mapPlaybackError(error)
            _events.tryEmit(SoundEvent.Failed(failedLoad, info.problem, info.expired))
        }
    }

    private fun loadIdForError(player: ExoPlayer, error: PlaybackException): Long? {
        val uid =
            (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid
                ?: return player.currentItemLoad()
        val tl = player.currentTimeline
        val idx = tl.getIndexOfPeriod(uid)
        val win = if (idx != C.INDEX_UNSET) tl.getPeriod(idx, Timeline.Period()).windowIndex else -1
        return loadIdAt(tl, win) ?: player.currentItemLoad()
    }

    private fun loadIdAt(timeline: Timeline, windowIndex: Int): Long? =
        if (windowIndex in 0 until timeline.windowCount) {
            timeline.getWindow(windowIndex, Timeline.Window()).mediaItem.loadId()
        } else null

    private fun Player.currentItemLoad(): Long? = currentMediaItem?.loadId()

    private fun MediaItem.loadId(): Long? =
        (localConfiguration?.tag as? Long) ?: parseLoadId(mediaId)
}

@OptIn(UnstableApi::class)
private fun buildAudioExoPlayer(context: Context, registry: MediaRegistry): ExoPlayer {
    // Direct construction avoids DefaultRenderersFactory and DefaultExtractorsFactory reflection
    // so R8 can strip video, image and subtitle code safely.
    val renderers = RenderersFactory { handler, _, audioListener, _, _ ->
        arrayOf(
            MediaCodecAudioRenderer(
                context,
                DefaultMediaCodecAdapterFactory(context),
                MediaCodecSelector.DEFAULT,
                false,
                handler,
                audioListener,
                DefaultAudioSink.Builder(context).build(),
            ),
        )
    }
    val noSubs = SubtitleParser.Factory.UNSUPPORTED
    val extractors = ExtractorsFactory {
        arrayOf(
            Mp3Extractor(),
            Mp4Extractor(noSubs, Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA),
            FragmentedMp4Extractor(noSubs, FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA),
            OggExtractor(),
            FlacExtractor(),
            MatroskaExtractor(noSubs, MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA),
            WavExtractor(),
            AdtsExtractor(),
            Ac3Extractor(),
            Ac4Extractor(),
            AmrExtractor(),
        )
    }
    val policy =
        object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorInfo): Long =
                if (isRetryableLoadError(info.exception)) super.getRetryDelayMsFor(info)
                else C.TIME_UNSET
        }
    val source =
        ProgressiveMediaSource.Factory(HttpSource.Factory(context, registry), extractors)
            .setLoadErrorHandlingPolicy(policy)
    val loadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 150, 2_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    val attrs =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    return ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(source)
        .setLoadControl(loadControl)
        .setLooper(Looper.getMainLooper())
        .setAudioAttributes(attrs, /* handleAudioFocus= */ true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
}
