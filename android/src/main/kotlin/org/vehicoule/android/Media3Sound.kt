package org.vehicoule.android

import android.content.Context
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent

private const val POSITION_TICK_MS = 500L

internal data class FailureInfo(val problem: Problem, val expired: Boolean = false)

internal fun parseLoadId(mediaId: String?): Long? = mediaId?.toLongOrNull()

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
            is InvalidRangeException,
            is java.io.EOFException -> return FailureInfo(Problem.UNAVAILABLE)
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

internal fun shouldPrepare(play: Boolean, released: Boolean) = play || !released

internal class TrackEvents {
    private val events = Channel<SoundEvent>(Channel.UNLIMITED)
    val flow = events.receiveAsFlow()
    var load: Long? = null
        private set

    var prepared: Long? = null
    var seek = 0L
    var started = false
    private var lastDuration: Long? = null

    fun reset(load: Long?, playing: Boolean = false) {
        this.load = load
        prepared = null
        seek = 0
        started = playing
        lastDuration = null
    }

    fun send(event: SoundEvent) {
        events.trySend(event)
    }

    fun duration(load: Long, duration: Long) {
        if (load == this.load && duration > 0L && duration != lastDuration) {
            lastDuration = duration
            send(SoundEvent.Length(load, duration))
        }
    }

    fun bufferingIntent(load: Long, position: Long, playWhenReady: Boolean, reason: Int) {
        when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ->
                moved(load, position, false, playWhenReady)
        }
    }

    fun moved(load: Long, positionMs: Long, playing: Boolean, playWhenReady: Boolean) {
        if (load == this.load && (playing || !playWhenReady))
            send(SoundEvent.Moved(load, seek, positionMs.coerceAtLeast(0L), playing))
    }
}

/** One audio player. The command queue preserves call order across threads. */
@OptIn(UnstableApi::class)
class Media3Sound(context: Context, private val scope: CoroutineScope) : Sound {

    private val appContext = context.applicationContext
    private val registry = MediaRegistry()
    private val track = TrackEvents()
    override val events = track.flow
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)

    // Main thread only below this line.
    private var released = false
    private var exo: ExoPlayer? = null
    private var tickerJob: Job? = null

    init {
        scope.launch { for (command in commands) command() }
        scope.launch { watchPlayback(appContext) }
    }

    internal fun requirePlayerOnMain(): ExoPlayer =
        exo
            ?: buildAudioExoPlayer(appContext, registry).also { player ->
                val listeners = Listeners()
                player.addListener(listeners)
                player.addAnalyticsListener(listeners)
                exo = player
            }

    internal fun releaseAudio() {
        commands.trySend {
            stopTicker()
            released = true
            exo?.pause()
            exo?.stop()
        }
    }

    override fun load(load: Long, media: Media, startMs: Long, play: Boolean) {
        commands.trySend {
            val player = requirePlayerOnMain()
            stopTicker()
            registry.clear()
            track.reset(load)
            player.setMediaItem(buildMediaItem(load, media), startMs.coerceAtLeast(0L))
            player.playWhenReady = play && PlaybackService.start(appContext)
            if (!shouldPrepare(player.playWhenReady, released)) return@trySend
            released = false
            player.prepare()
        }
    }

    override fun prepare(load: Long, media: Media?) {
        commands.trySend {
            val player = requirePlayerOnMain()
            clearPrepared(player)
            if (media == null || track.load == null || player.mediaItemCount == 0) return@trySend
            track.prepared = load
            player.addMediaItem(buildMediaItem(load, media))
        }
    }

    override fun play() {
        commands.trySend {
            val player = requirePlayerOnMain()
            val load = track.load ?: return@trySend
            if (!PlaybackService.start(appContext)) return@trySend
            released = false
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
            if (player.playWhenReady && !player.isPlaying) track.send(SoundEvent.Stalled(load))
        }
    }

    override fun pause() {
        commands.trySend { exo?.pause() }
    }

    override fun seek(seek: Long, positionMs: Long) {
        commands.trySend {
            val player = exo ?: return@trySend
            if (track.load == null) return@trySend
            track.seek = seek
            player.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    override fun stop() {
        commands.trySend {
            stopTicker()
            registry.clear()
            track.reset(null)
            exo?.pause()
            exo?.stop()
            exo?.clearMediaItems()
        }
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
        track.prepared?.let(registry::unregister)
        track.prepared = null
        val next = player.currentMediaItemIndex + 1
        if (next in 1 until player.mediaItemCount)
            player.removeMediaItems(next, player.mediaItemCount)
    }

    private fun Player.reportPosition(load: Long, position: Long = currentPosition) =
        track.moved(load, position, isPlaying, playWhenReady)

    private fun startTicker(player: Player) {
        stopTicker()
        tickerJob = scope.launch {
            while (true) {
                delay(POSITION_TICK_MS)
                if (!player.isPlaying) break
                player.reportPosition(player.currentItemLoad() ?: break)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private inner class Listeners : Player.Listener, AnalyticsListener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = exo ?: return
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val nextLoad = mediaItem?.loadId() ?: return
            if (nextLoad != track.prepared || player.currentMediaItem?.loadId() != nextLoad) return

            track.load?.let(registry::unregister)
            val index = player.currentMediaItemIndex
            if (index > 0) player.removeMediaItems(0, index)
            track.reset(nextLoad, playing = player.isPlaying)

            track.send(SoundEvent.Started(nextLoad))
            track.duration(nextLoad, player.duration)
            if (!player.isPlaying && player.playWhenReady) track.send(SoundEvent.Stalled(nextLoad))
            else player.reportPosition(nextLoad)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val player = exo ?: return
            val load = player.currentItemLoad() ?: return
            if (player.playbackState == Player.STATE_BUFFERING)
                track.bufferingIntent(load, player.currentPosition, playWhenReady, reason)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = exo ?: return
            val load = player.currentItemLoad() ?: return
            if (isPlaying) {
                track.started = true
                startTicker(player)
                track.duration(load, player.duration)
                player.reportPosition(load)
            } else {
                stopTicker()
                if (!track.started || player.playbackState != Player.STATE_READY) return
                // A playing item that stays ready has been paused or lost audio focus.
                track.send(SoundEvent.Moved(load, track.seek, player.currentPosition, false))
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exo ?: return
            val load = player.currentItemLoad() ?: return
            track.duration(load, player.duration)
            when (playbackState) {
                Player.STATE_BUFFERING ->
                    if (track.started && player.playWhenReady) {
                        stopTicker()
                        track.send(SoundEvent.Stalled(load))
                    }
                Player.STATE_READY -> if (!player.playWhenReady) player.reportPosition(load)
                Player.STATE_ENDED -> {
                    stopTicker()
                    track.send(SoundEvent.Ended(load, track.seek))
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
                Player.DISCONTINUITY_REASON_INTERNAL ->
                    player.reportPosition(
                        newPosition.mediaItem?.loadId() ?: return,
                        newPosition.positionMs,
                    )
                else -> Unit
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val player = exo ?: return
            player.currentItemLoad()?.let { track.duration(it, player.duration) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = exo ?: return
            val failedLoad = loadIdForError(player, error) ?: return
            when (failedLoad) {
                track.load -> stopTicker()
                track.prepared -> clearPrepared(player)
                else -> return
            }
            val info = mapPlaybackError(error)
            track.send(SoundEvent.Failed(failedLoad, info.problem, info.expired))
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
            if (failedLoad != track.prepared || failedLoad == track.load) return
            clearPrepared(player)
            val info = mapPlaybackError(error)
            track.send(SoundEvent.Failed(failedLoad, info.problem, info.expired))
        }
    }

    private fun loadIdForError(player: ExoPlayer, error: PlaybackException): Long? {
        val uid =
            (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid
                ?: return player.currentItemLoad()
        val tl = player.currentTimeline
        val idx = tl.getIndexOfPeriod(uid)
        if (idx == C.INDEX_UNSET) return null
        return loadIdAt(tl, tl.getPeriod(idx, Timeline.Period()).windowIndex)
    }

    private fun loadIdAt(timeline: Timeline, index: Int): Long? =
        if (index !in 0 until timeline.windowCount) null
        else timeline.getWindow(index, Timeline.Window()).mediaItem.loadId()

    private fun Player.currentItemLoad(): Long? =
        currentMediaItem?.loadId()?.takeIf { it == track.load }

    private fun MediaItem.loadId(): Long? =
        (localConfiguration?.tag as? Long) ?: parseLoadId(mediaId)
}

@OptIn(UnstableApi::class)
private fun buildAudioExoPlayer(context: Context, registry: MediaRegistry): ExoPlayer {
    // Avoid reflection so R8 can strip video, image and subtitle code.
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
    val attrs = AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    return ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(source)
        .setLoadControl(loadControl)
        .setLooper(Looper.getMainLooper())
        .setAudioAttributes(attrs, /* handleAudioFocus= */ true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
}
