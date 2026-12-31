package org.vehicoule.android

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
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

@OptIn(UnstableApi::class)
internal fun buildAudioExoPlayer(context: Context, registry: MediaRegistry): ExoPlayer {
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
