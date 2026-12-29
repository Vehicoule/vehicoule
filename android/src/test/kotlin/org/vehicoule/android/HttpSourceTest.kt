package org.vehicoule.android

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.FileDataSource
import java.io.EOFException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

class HttpSourceTest {

    @Test
    fun buildRangeHeadersAlwaysSendsRangeAndIdentity() {
        val fromZero =
            buildRangeHeaders(
                mediaHeaders =
                    mapOf(
                        "Authorization" to "Bearer tok",
                        "range" to "bytes=999-",
                        "Accept-Encoding" to "gzip",
                    ),
                position = 0L,
                length = C.LENGTH_UNSET.toLong(),
            )
        assertEquals("Bearer tok", fromZero["Authorization"])
        assertEquals("bytes=0-", fromZero["Range"])
        assertEquals("identity", fromZero["Accept-Encoding"])
        assertEquals(3, fromZero.size)

        val bounded = buildRangeHeaders(emptyMap(), position = 100L, length = 50L)
        assertEquals("bytes=100-149", bounded["Range"])
        assertEquals("identity", bounded["Accept-Encoding"])
    }

    @Test
    fun parseContentRangeValidAndInvalid() {
        assertEquals(ContentRange(0, 99, 1000), parseContentRange("bytes 0-99/1000"))
        assertEquals(ContentRange(50, 99, null), parseContentRange("BYTES 50-99/*"))
        assertNull(parseContentRange("bytes 100-50/1000"))
        assertNull(parseContentRange("bytes 0-1000/1000"))
        assertNull(parseContentRange("items 0-99/1000"))
        assertNull(parseContentRange("bytes */1000"))
    }

    @Test
    fun planRangeResponseHandles206Variants() {
        val ok =
            planRangeResponse(
                status = 206,
                headers = mapOf("content-range" to "bytes 10-109/500", "content-length" to "100"),
                requestedStart = 10L,
                requestedLength = C.LENGTH_UNSET.toLong(),
            )
        assertEquals(
            RangePlan.Ok(skipBytes = 0L, responseRemaining = 100L, resourceRemaining = 490L),
            ok,
        )

        val wrongStart =
            planRangeResponse(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-99/500"),
                requestedStart = 10L,
                requestedLength = C.LENGTH_UNSET.toLong(),
            )
        assertIs<RangePlan.InvalidRange>(wrongStart)

        val missingHeader =
            planRangeResponse(
                status = 206,
                headers = emptyMap(),
                requestedStart = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
            )
        assertIs<RangePlan.InvalidRange>(missingHeader)

        val mismatchedLength =
            planRangeResponse(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-99/500", "content-length" to "50"),
                requestedStart = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
            )
        assertIs<RangePlan.InvalidRange>(mismatchedLength)
    }

    @Test
    fun planRangeResponseHandles200And416AndErrors() {
        val okFromZero =
            planRangeResponse(
                status = 200,
                headers = mapOf("content-length" to "300"),
                requestedStart = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
            )
        assertEquals(
            RangePlan.Ok(skipBytes = 0L, responseRemaining = 300L, resourceRemaining = 300L),
            okFromZero,
        )

        val okLater =
            planRangeResponse(
                status = 200,
                headers = mapOf("content-length" to "300"),
                requestedStart = 120L,
                requestedLength = 50L,
            )
        assertEquals(
            RangePlan.Ok(skipBytes = 120L, responseRemaining = 50L, resourceRemaining = 50L),
            okLater,
        )

        assertEquals(
            RangePlan.OutOfRange,
            planRangeResponse(
                200,
                mapOf("content-length" to "100"),
                requestedStart = 101L,
                requestedLength = -1L,
            ),
        )
        assertEquals(
            RangePlan.Empty,
            planRangeResponse(
                200,
                mapOf("content-length" to "100"),
                requestedStart = 100L,
                requestedLength = -1L,
            ),
        )
        assertEquals(
            RangePlan.Empty,
            planRangeResponse(
                416,
                mapOf("content-range" to "bytes */100"),
                requestedStart = 100L,
                requestedLength = -1L,
            ),
        )
        assertEquals(
            RangePlan.OutOfRange,
            planRangeResponse(
                416,
                mapOf("content-range" to "bytes */100"),
                requestedStart = 200L,
                requestedLength = -1L,
            ),
        )
        assertEquals(
            RangePlan.HttpError(403),
            planRangeResponse(403, emptyMap(), requestedStart = 0L, requestedLength = -1L),
        )
    }

    @Test
    fun schemesAndInternalUris() {
        val content = FileDataSource()
        assertIs<FileDataSource>(localSource("file") { error("Expected file") })
        assertTrue(content === localSource("content") { content })
        for (scheme in listOf("http", "https", "rtsp", "android.resource", null)) {
            assertNull(localSource(scheme) { error("Unexpected content") })
        }

        assertTrue(isAllowedRemoteScheme("https"))
        assertTrue(isAllowedRemoteScheme("http"))
        assertFalse(isAllowedRemoteScheme("file"))

        assertEquals("https", uriSchemeOf("https://example.test/track.mp3"))
        assertNull(uriSchemeOf("/storage/emulated/0/track.mp3"))
        assertEquals(42L, parseInternalLoadId(internalMediaUri(42L)))
        assertNull(parseInternalLoadId("vehicoule://other/42"))
    }

    @Test
    fun readerStreamsCapped206ChunksAndContinues() {
        val data = ByteArray(25) { it.toByte() }
        val requests = mutableListOf<Request>()
        val http = FakeHttp { req ->
            requests += req
            val start = req.headers["Range"]!!.removePrefix("bytes=").substringBefore('-').toInt()
            val end = minOf(start + 9, data.size - 1)
            val slice = data.copyOfRange(start, end + 1)
            FakeReply(
                status = 206,
                headers = mapOf("content-range" to "bytes $start-$end/${data.size}"),
                chunks =
                    listOf(ByteArray(0), slice.copyOfRange(0, 3), slice.copyOfRange(3, slice.size)),
            )
        }

        val reader = HttpRangeReader(http, "https://example.test/audio.ogg", mapOf("X-Test" to "1"))
        val total = reader.open(0L, C.LENGTH_UNSET.toLong())
        assertEquals(25L, total)

        val out = ByteArray(25)
        var read = 0
        val buf = ByteArray(4)
        while (true) {
            val n = reader.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            System.arraycopy(buf, 0, out, read, n)
            read += n
        }
        reader.close()

        assertEquals(25, read)
        assertContentEquals(data, out)
        assertEquals(
            listOf("bytes=0-", "bytes=10-", "bytes=20-"),
            requests.map { it.headers["Range"] },
        )
        assertTrue(
            requests.all {
                it.headers["Accept-Encoding"] == "identity" && it.headers["X-Test"] == "1"
            },
        )
    }

    @Test
    fun readerSkipsPrefixOn200ToLaterRange() {
        val data = "0123456789abcdefghij".encodeToByteArray()
        val http = FakeHttp {
            FakeReply(
                status = 200,
                headers = mapOf("content-length" to data.size.toString()),
                chunks =
                    listOf(
                        data.copyOfRange(0, 6),
                        data.copyOfRange(6, 15),
                        data.copyOfRange(15, 20),
                    ),
            )
        }

        val reader = HttpRangeReader(http, "https://example.test/track.mp3", emptyMap())
        assertEquals(10L, reader.open(10L, C.LENGTH_UNSET.toLong()))
        val out = ByteArray(10)
        var total = 0
        while (total < out.size) {
            val n = reader.read(out, total, out.size - total)
            if (n == C.RESULT_END_OF_INPUT) break
            total += n
        }
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(ByteArray(4), 0, 4))
        reader.close()
        assertEquals("abcdefghij", out.decodeToString())
    }

    @Test
    fun readerFailsCleanlyOn200ShortOfStartAndWrong206StartAndPrematureEof() {
        val short200 = FakeHttp {
            FakeReply(status = 200, headers = emptyMap(), chunks = listOf(byteArrayOf(1, 2, 3)))
        }
        val ex =
            assertFailsWith<DataSourceException> {
                HttpRangeReader(short200, "https://example.test/a", emptyMap()).open(10L, -1L)
            }
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, ex.reason)

        val closed = AtomicBoolean(false)
        val bad206 = FakeHttp {
            FakeReply(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-9/100"),
                chunks = emptyList(),
                onClose = { closed.set(true) },
            )
        }
        assertFailsWith<InvalidRangeException> {
            HttpRangeReader(bad206, "https://example.test/a", emptyMap()).open(5L, -1L)
        }
        assertTrue(closed.get())

        val truncated = FakeHttp {
            FakeReply(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-9/10"),
                chunks = listOf(byteArrayOf(1, 2, 3)),
            )
        }
        val reader = HttpRangeReader(truncated, "https://example.test/a", emptyMap())
        assertEquals(10L, reader.open(0L, -1L))
        assertEquals(3, reader.read(ByteArray(10), 0, 10))
        assertFailsWith<EOFException> { reader.read(ByteArray(10), 0, 10) }
        reader.close()
    }

    @Test
    fun closeAsSendReturnsReleasesTheReplyOnce() {
        var closes = 0
        lateinit var reader: HttpRangeReader
        val http = FakeHttp {
            reader.close()
            FakeReply(200, emptyMap(), emptyList()) { closes++ }
        }
        reader = HttpRangeReader(http, "https://example.test/a", emptyMap())
        assertFailsWith<InterruptedIOException> { reader.open(0L, -1L) }
        reader.close()
        assertEquals(1, closes)
    }

    @Test
    fun cancellationAtHandoffClosesReplyBeforeOpenThrows() {
        var closes = 0
        val http = FakeHttp {
            currentCoroutineContext().cancel()
            FakeReply(200, emptyMap(), emptyList()) { closes++ }
        }
        val reader = HttpRangeReader(http, "https://example.test/a", emptyMap())
        assertFailsWith<InterruptedIOException> { reader.open(0L, -1L) }
        assertEquals(1, closes)
        reader.close()
        assertEquals(1, closes)
    }

    @Test
    fun refusesBytesBeyondAnnouncedSegment() {
        val http = FakeHttp {
            FakeReply(206, mapOf("content-range" to "bytes 0-1/8"), listOf(ByteArray(3)))
        }
        val reader = HttpRangeReader(http, "https://example.test/a", emptyMap())
        assertEquals(8L, reader.open(0L, -1L))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(8), 0, 8) }
        reader.close()
    }

    @Test
    fun rejectsExtraChunkBeforeOpeningNextSegment() {
        var requests = 0
        val http = FakeHttp {
            requests++
            FakeReply(
                206,
                mapOf("content-range" to "bytes 0-1/8"),
                listOf(ByteArray(2), ByteArray(1)),
            )
        }
        val reader = HttpRangeReader(http, "https://example.test/a", emptyMap())
        assertEquals(8L, reader.open(0L, -1L))
        assertEquals(2, reader.read(ByteArray(8), 0, 8))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(8), 0, 8) }
        assertEquals(1, requests)
        reader.close()
    }

    @Test
    fun boundedReadMayEndInsideAWholeResponse() {
        for (status in listOf(200, 206)) {
            val http = FakeHttp {
                FakeReply(status, mapOf("content-range" to "bytes 0-7/8"), listOf(ByteArray(8)))
            }
            val reader = HttpRangeReader(http, "https://example.test/a", emptyMap())
            assertEquals(2L, reader.open(0L, 2L))
            assertEquals(2, reader.read(ByteArray(8), 0, 8))
            assertEquals(C.RESULT_END_OF_INPUT, reader.read(ByteArray(8), 0, 8))
            reader.close()
        }
    }

    @Test
    fun closeCancelsInFlightRequest() {
        val started = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val http = FakeHttp {
            started.countDown()
            try {
                awaitCancellation()
            } finally {
                cancelled.set(true)
            }
        }
        val reader = HttpRangeReader(http, "https://example.test/slow", emptyMap())
        var caught: Throwable? = null
        val done = CountDownLatch(1)
        thread {
            try {
                reader.open(0L, -1L)
            } catch (t: Throwable) {
                caught = t
            } finally {
                done.countDown()
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        reader.close()
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(cancelled.get())
        assertIs<InterruptedIOException>(caught)
    }

    @Test
    fun readerPropagatesHttpFailedAndStatusErrors() {
        val offline = FakeHttp { throw HttpFailed(HttpFailed.Reason.OFFLINE) }
        val failed =
            assertFailsWith<HttpFailedIoException> {
                HttpRangeReader(offline, "https://example.test/a", emptyMap()).open(0L, -1L)
            }
        assertEquals(HttpFailed.Reason.OFFLINE, failed.failed.reason)

        val forbidden = FakeHttp {
            FakeReply(status = 403, headers = emptyMap(), chunks = emptyList())
        }
        val statusEx =
            assertFailsWith<HttpStatusIoException> {
                HttpRangeReader(forbidden, "https://example.test/a", emptyMap()).open(0L, -1L)
            }
        assertEquals(403, statusEx.status)
    }

    @Test
    fun registryUnregisterCancelsAttachedReaders() {
        val started = CountDownLatch(1)
        val http = FakeHttp {
            started.countDown()
            awaitCancellation()
        }
        val registry = MediaRegistry()
        val media = Media("https://example.test/song.mp3", http = http)
        registry.register(7L, media)
        val reader = HttpRangeReader(http, media.location, emptyMap())
        assertTrue(registry.attach(7L, reader))

        val done = CountDownLatch(1)
        var caught: Throwable? = null
        thread {
            try {
                reader.open(0L, -1L)
            } catch (t: Throwable) {
                caught = t
            } finally {
                done.countDown()
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        registry.unregister(7L)
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertIs<InterruptedIOException>(caught)
        assertNull(registry.lookup(7L))
    }

    private class FakeHttp(private val handler: suspend (Request) -> Reply) : Http {
        override suspend fun send(request: Request): Reply = handler(request)
    }

    private class FakeReply(
        override val status: Int,
        override val headers: Map<String, String>,
        chunks: List<ByteArray>,
        private val onClose: () -> Unit = {},
    ) : Reply {
        private val iterator = chunks.iterator()

        override suspend fun read(): ByteArray? = if (iterator.hasNext()) iterator.next() else null

        override fun close() {
            onClose()
        }
    }
}
