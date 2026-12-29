package org.vehicoule.android

import androidx.media3.common.PlaybackException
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
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed

class Media3SoundTest {

    @Test
    fun mapsHttpStatusCodesToProblemAndExpired() {
        assertEquals(FailureInfo(Problem.UNAVAILABLE, expired = true), mapHttpStatusError(401))
        assertEquals(FailureInfo(Problem.UNAVAILABLE, expired = true), mapHttpStatusError(403))
        assertEquals(FailureInfo(Problem.UNAVAILABLE, expired = true), mapHttpStatusError(410))
        assertEquals(
            FailureInfo(Problem.TOO_MANY_REQUESTS, expired = false),
            mapHttpStatusError(429),
        )
        assertEquals(FailureInfo(Problem.NOT_FOUND, expired = false), mapHttpStatusError(404))
        assertEquals(FailureInfo(Problem.UNAVAILABLE, expired = false), mapHttpStatusError(500))
        assertEquals(FailureInfo(Problem.UNAVAILABLE, expired = false), mapHttpStatusError(503))
    }

    @Test
    fun mapsExceptionChains() {
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(IOException(HttpStatusIoException(403, emptyMap()))),
        )
        assertEquals(
            FailureInfo(Problem.OFFLINE, expired = false),
            mapPlaybackError(
                IOException(HttpFailedIoException(HttpFailed(HttpFailed.Reason.OFFLINE))),
            ),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.BLOCKED))),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = false),
            mapPlaybackError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.TIMEOUT))),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(DisallowedSchemeException("ftp")),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = true),
            mapPlaybackError(MalformedURLException("bad")),
        )
        assertEquals(
            FailureInfo(Problem.NOT_FOUND, expired = false),
            mapPlaybackError(FileNotFoundException("missing")),
        )
        assertEquals(
            FailureInfo(Problem.NOT_FOUND, expired = false),
            mapPlaybackError(NoSuchFileException("gone")),
        )
        assertEquals(
            FailureInfo(Problem.NOT_FOUND, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND),
        )
        assertEquals(
            FailureInfo(Problem.OFFLINE, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = false),
            mapPlaybackErrorCode(PlaybackException.ERROR_CODE_DECODING_FAILED),
        )
        assertEquals(
            FailureInfo(Problem.UNAVAILABLE, expired = false),
            mapPlaybackError(IOException("other")),
        )
    }

    @Test
    fun retryPolicyFailsFastOnNonRetryableErrors() {
        assertFalse(isRetryableLoadError(HttpStatusIoException(401, emptyMap())))
        assertFalse(isRetryableLoadError(HttpStatusIoException(403, emptyMap())))
        assertFalse(isRetryableLoadError(HttpStatusIoException(404, emptyMap())))
        assertFalse(isRetryableLoadError(HttpStatusIoException(410, emptyMap())))
        assertFalse(isRetryableLoadError(HttpStatusIoException(429, emptyMap())))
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

        assertTrue(isRetryableLoadError(HttpStatusIoException(503, emptyMap())))
        assertTrue(
            isRetryableLoadError(HttpFailedIoException(HttpFailed(HttpFailed.Reason.TIMEOUT))),
        )
        assertTrue(isRetryableLoadError(IOException("reset")))
    }

    @Test
    fun parsesLoadIds() {
        assertEquals(123L, parseLoadId("123"))
        assertNull(parseLoadId("not-a-number"))
        assertNull(parseLoadId(null))
    }
}
