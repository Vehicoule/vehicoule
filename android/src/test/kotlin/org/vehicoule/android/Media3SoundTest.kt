package org.vehicoule.android

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSourceException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.MalformedURLException
import java.nio.file.NoSuchFileException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.HttpFailedIoException
import org.vehicoule.engine.HttpStatusIoException
import org.vehicoule.engine.InvalidRangeException
import org.vehicoule.engine.ReadFailure
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.readFailure

class Media3SoundTest {

    @Test
    fun systemPauseWhileBufferingPrecedesTheFailureOfThatLoad() = runBlocking {
        for (reason in
            listOf(
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
            )) {
            val events = TrackEvents()
            events.reset(2, playing = true)
            events.seek = 3
            events.bufferingIntent(1, 100, false, reason)
            events.bufferingIntent(2, 101, true, reason)
            events.bufferingIntent(2, 102, false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            events.bufferingIntent(2, 103, false, reason)
            events.send(SoundEvent.Failed(2, Problem.UNAVAILABLE, true))
            assertEquals(SoundEvent.Moved(2, 3, 103, false), events.flow.first())
        }
    }

    @Test
    fun pausedOpenAfterShutdownWaitsForExplicitPlay() {
        assertFalse(shouldPrepare(play = false, released = true))
        assertTrue(shouldPrepare(play = true, released = true))
        assertTrue(shouldPrepare(play = false, released = false))
    }

    @Test
    fun malformedRangeAndShortBodyAreNotOffline() {
        for (cause in listOf(InvalidRangeException("wrong start"), java.io.EOFException())) {
            val error =
                object :
                    PlaybackException(
                        "load",
                        IOException(cause),
                        ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        android.os.Bundle.EMPTY,
                        0L,
                    ) {}
            assertEquals(ReadFailure(Problem.UNAVAILABLE), mapPlaybackError(error))
        }
    }

    @Test
    fun mapsHttpStatusCodesToProblemAndExpired() {
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            readFailure(HttpStatusIoException(401)),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            readFailure(HttpStatusIoException(403)),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            readFailure(HttpStatusIoException(410)),
        )
        assertEquals(
            ReadFailure(Problem.TOO_MANY_REQUESTS, expired = false),
            readFailure(HttpStatusIoException(429)),
        )
        assertEquals(
            ReadFailure(Problem.NOT_FOUND, expired = false),
            readFailure(HttpStatusIoException(404)),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = false),
            readFailure(HttpStatusIoException(500)),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = false),
            readFailure(HttpStatusIoException(503)),
        )
    }

    @Test
    fun mapsExceptionChains() {
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(IOException(HttpStatusIoException(403))),
        )
        assertEquals(
            ReadFailure(Problem.OFFLINE, expired = false),
            mapPlaybackError(
                IOException(HttpFailedIoException(HttpFailed(HttpFailed.Reason.OFFLINE))),
            ),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.BLOCKED))),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = false),
            mapPlaybackError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.TIMEOUT))),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(DisallowedSchemeException("ftp")),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(MalformedURLException("bad")),
        )
        assertEquals(
            ReadFailure(Problem.NOT_FOUND, expired = false),
            mapPlaybackError(FileNotFoundException("missing")),
        )
        assertEquals(
            ReadFailure(Problem.NOT_FOUND, expired = false),
            mapPlaybackError(NoSuchFileException("gone")),
        )
        assertEquals(
            ReadFailure(Problem.NOT_FOUND, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND),
        )
        assertEquals(
            ReadFailure(Problem.OFFLINE, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_DECODING_FAILED),
        )
        assertEquals(
            ReadFailure(Problem.UNAVAILABLE, expired = false),
            mapPlaybackError(IOException("other")),
        )
    }

    @Test
    fun retryPolicyFailsFastOnNonRetryableErrors() {
        assertFalse(isRetryableLoadError(HttpStatusIoException(401)))
        assertFalse(isRetryableLoadError(HttpStatusIoException(403)))
        assertFalse(isRetryableLoadError(HttpStatusIoException(404)))
        assertFalse(isRetryableLoadError(HttpStatusIoException(410)))
        assertFalse(isRetryableLoadError(HttpStatusIoException(429)))
        assertFalse(
            isRetryableLoadError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.OFFLINE))),
        )
        assertFalse(
            isRetryableLoadError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.BLOCKED))),
        )
        assertFalse(isRetryableLoadError(DisallowedSchemeException("http")))
        assertFalse(isRetryableLoadError(InvalidRangeException("wrong start")))
        assertFalse(isRetryableLoadError(FileNotFoundException("gone")))
        assertFalse(
            isRetryableLoadError(
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE),
            ),
        )

        assertTrue(isRetryableLoadError(HttpStatusIoException(503)))
        assertTrue(
            isRetryableLoadError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.TIMEOUT))),
        )
        assertTrue(isRetryableLoadError(IOException("reset")))
    }

    @Test
    fun lateReaderGetsEveryEventInOrder() = runBlocking {
        val events = TrackEvents()
        val sent = List(1024) { SoundEvent.Ended(it.toLong(), 0) }
        sent.forEach(events::send)
        val received = withTimeoutOrNull(1000) { events.flow.take(sent.size).toList() }
        assertEquals(sent.size, received?.size)
        assertEquals(sent, received)
    }

    @Test
    fun lateDurationCannotHideTheNewTracksLength() = runBlocking {
        val events = TrackEvents()
        events.reset(2)
        events.moved(1, 4, playing = true, playWhenReady = true)
        events.duration(1, 1234)
        events.duration(2, 1234)
        events.send(SoundEvent.Ended(2, 0))
        assertEquals(SoundEvent.Length(2, 1234), events.flow.first())
    }

    @Test
    fun readyWhileWaitingForSoundIsNotAPause() = runBlocking {
        val events = TrackEvents()
        events.reset(2)
        events.moved(2, 10, playing = false, playWhenReady = true)
        events.moved(2, 11, playing = true, playWhenReady = true)
        events.moved(2, 12, playing = false, playWhenReady = false)
        assertEquals(
            listOf(SoundEvent.Moved(2, 0, 11, true), SoundEvent.Moved(2, 0, 12, false)),
            withTimeoutOrNull(1000) { events.flow.take(2).toList() },
        )
    }

    @Test
    fun parsesLoadIds() {
        assertEquals(123L, parseLoadId("123"))
        assertNull(parseLoadId("not-a-number"))
        assertNull(parseLoadId(null))
    }
}
