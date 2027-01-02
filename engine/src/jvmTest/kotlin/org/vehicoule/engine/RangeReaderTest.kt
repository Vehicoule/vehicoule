package org.vehicoule.engine

import java.io.EOFException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext

class RangeReaderTest {
    private val ranges = mutableListOf<String>()

    private fun reader(vararg parts: String): RangeReader {
        val http =
            object : Http {
                override suspend fun send(request: Request): Reply {
                    val part = parts[ranges.size]
                    ranges += request.headers.getValue("Range")
                    return object : Reply {
                        override val status = if (part.startsWith("*")) 416 else 206
                        override val headers =
                            if (part == "*") emptyMap() else mapOf("content-range" to "bytes $part")
                        private var sent = false

                        override suspend fun read(): ByteArray? {
                            if (sent) return null
                            sent = true
                            val start = part.substringBefore('-').toInt()
                            return byteArrayOf(start.toByte(), (start + 1).toByte())
                        }

                        override fun close() {}
                    }
                }
            }
        return RangeReader(http, "https://example.test/a", emptyMap())
    }

    @Test
    fun unknownTotalContinuesUntilConfirmedEnd() {
        val reader = reader("2-3/*", "4-5/*", "*/6")
        assertEquals(-1L, reader.open(2, -1))
        val data = ByteArray(4)
        assertEquals(2, reader.read(data, 0, 4))
        assertEquals(2, reader.read(data, 2, 2))
        assertEquals(-1, reader.read(data, 0, 4))
        assertContentEquals(byteArrayOf(2, 3, 4, 5), data)
        assertEquals(listOf("bytes=2-", "bytes=4-", "bytes=6-"), ranges)
        reader.close()
    }

    @Test
    fun aRefusalWithoutASizeAfterTheLastPartIsTheEnd() {
        val reader = reader("2-3/*", "*")
        assertEquals(-1L, reader.open(2, -1))
        assertEquals(2, reader.read(ByteArray(2), 0, 2))
        assertEquals(-1, reader.read(ByteArray(2), 0, 2))
        reader.close()
    }

    @Test
    fun unknownTotalRespectsTheRequestedEnd() {
        val reader = reader("2-3/*", "4-5/*")
        assertEquals(3L, reader.open(2, 3))
        val data = ByteArray(3)
        assertEquals(2, reader.read(data, 0, 3))
        assertEquals(1, reader.read(data, 2, 1))
        assertEquals(-1, reader.read(data, 0, 3))
        assertEquals(listOf("bytes=2-4", "bytes=4-4"), ranges)
        reader.close()
    }

    @Test
    fun aKnownTotalSurvivesAWildcardSegment() {
        val reader = reader("2-3/*", "4-5/8", "6-7/*")
        assertEquals(-1L, reader.open(2, -1))
        val data = ByteArray(6)
        for (i in 0..4 step 2) assertEquals(2, reader.read(data, i, 2))
        assertEquals(-1, reader.read(data, 0, 6))
        assertContentEquals(byteArrayOf(2, 3, 4, 5, 6, 7), data)
        reader.close()
    }

    @Test
    fun anEarlyEndCannotOverrideAKnownTotal() {
        val reader = reader("2-3/8", "*/4")
        assertEquals(6L, reader.open(2, -1))
        assertEquals(2, reader.read(ByteArray(2), 0, 2))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(2), 0, 2) }
        reader.close()
    }

    @Test
    fun laterRangesCannotChangeTheTotalEvenOnABoundedRead() {
        val reader = reader("2-3/8", "4-5/9")
        assertEquals(3L, reader.open(2, 3))
        assertEquals(2, reader.read(ByteArray(3), 0, 3))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(3), 0, 3) }
        reader.close()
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

        val reader = RangeReader(http, "https://example.test/audio.ogg", mapOf("X-Test" to "1"))
        val total = reader.open(0L, -1L)
        assertEquals(25L, total)

        val out = ByteArray(25)
        var read = 0
        val buf = ByteArray(4)
        while (true) {
            val n = reader.read(buf, 0, buf.size)
            if (n == -1) break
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

        val reader = RangeReader(http, "https://example.test/track.mp3", emptyMap())
        assertEquals(10L, reader.open(10L, -1L))
        val out = ByteArray(10)
        var total = 0
        while (total < out.size) {
            val n = reader.read(out, total, out.size - total)
            if (n == -1) break
            total += n
        }
        assertEquals(-1, reader.read(ByteArray(4), 0, 4))
        reader.close()
        assertEquals("abcdefghij", out.decodeToString())
    }

    @Test
    fun readerFailsCleanlyOn200ShortOfStartAndWrong206StartAndPrematureEof() {
        val short200 = FakeHttp {
            FakeReply(status = 200, headers = emptyMap(), chunks = listOf(byteArrayOf(1, 2, 3)))
        }
        assertFailsWith<PastEndException> {
            RangeReader(short200, "https://example.test/a", emptyMap()).open(10L, -1L)
        }

        val closed = CountDownLatch(1)
        val bad206 = FakeHttp {
            FakeReply(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-9/100"),
                chunks = emptyList(),
                onClose = closed::countDown,
            )
        }
        assertFailsWith<InvalidRangeException> {
            RangeReader(bad206, "https://example.test/a", emptyMap()).open(5L, -1L)
        }
        assertTrue(closed.await(2, TimeUnit.SECONDS))

        val truncated = FakeHttp {
            FakeReply(
                status = 206,
                headers = mapOf("content-range" to "bytes 0-9/10"),
                chunks = listOf(byteArrayOf(1, 2, 3)),
            )
        }
        val reader = RangeReader(truncated, "https://example.test/a", emptyMap())
        assertEquals(10L, reader.open(0L, -1L))
        assertEquals(3, reader.read(ByteArray(10), 0, 10))
        assertFailsWith<EOFException> { reader.read(ByteArray(10), 0, 10) }
        reader.close()
    }

    @Test
    fun closeAsSendReturnsReleasesTheReplyOnce() {
        val closes = Semaphore(0)
        lateinit var reader: RangeReader
        val http = FakeHttp {
            reader.close()
            FakeReply(200, emptyMap(), emptyList()) { closes.release() }
        }
        reader = RangeReader(http, "https://example.test/a", emptyMap())
        assertFailsWith<InterruptedIOException> { reader.open(0L, -1L) }
        reader.close()
        assertTrue(closes.tryAcquire(2, TimeUnit.SECONDS))
        assertFalse(closes.tryAcquire(50, TimeUnit.MILLISECONDS))
    }

    @Test
    fun cancellationAtHandoffClosesReplyBeforeOpenThrows() {
        val closes = Semaphore(0)
        val http = FakeHttp {
            currentCoroutineContext().cancel()
            FakeReply(200, emptyMap(), emptyList()) { closes.release() }
        }
        val reader = RangeReader(http, "https://example.test/a", emptyMap())
        assertFailsWith<InterruptedIOException> { reader.open(0L, -1L) }
        reader.close()
        assertTrue(closes.tryAcquire(2, TimeUnit.SECONDS))
        assertFalse(closes.tryAcquire(50, TimeUnit.MILLISECONDS))
    }

    @Test
    fun boundedReadMayEndInsideAWholeResponse() {
        for (status in listOf(200, 206)) {
            val http = FakeHttp {
                FakeReply(status, mapOf("content-range" to "bytes 0-7/8"), listOf(ByteArray(8)))
            }
            val reader = RangeReader(http, "https://example.test/a", emptyMap())
            assertEquals(2L, reader.open(0L, 2L))
            assertEquals(2, reader.read(ByteArray(8), 0, 8))
            assertEquals(-1, reader.read(ByteArray(8), 0, 8))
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
        val reader = RangeReader(http, "https://example.test/slow", emptyMap())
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
                RangeReader(offline, "https://example.test/a", emptyMap()).open(0L, -1L)
            }
        assertEquals(HttpFailed.Reason.OFFLINE, failed.failed.reason)

        val forbidden = FakeHttp {
            FakeReply(status = 403, headers = emptyMap(), chunks = emptyList())
        }
        val statusEx =
            assertFailsWith<HttpStatusIoException> {
                RangeReader(forbidden, "https://example.test/a", emptyMap()).open(0L, -1L)
            }
        assertEquals(403, statusEx.status)
    }

    @Test
    fun bytesBeyondTheAnnouncedPartAreLeftOut() {
        val data = ByteArray(8) { it.toByte() }
        val http = FakeHttp {
            val from = it.headers.getValue("Range").filter(Char::isDigit).toInt()
            FakeReply(
                206,
                mapOf("content-range" to "bytes $from-${from + 3}/8"),
                listOf(data.copyOfRange(from, 4 + from), ByteArray(3) { 99 }),
            )
        }
        val reader = RangeReader(http, "https://example.test/a", emptyMap())
        assertEquals(8L, reader.open(0L))
        val got = ByteArray(8)
        assertEquals(4, reader.read(got, 0, 8))
        assertEquals(4, reader.read(got, 4, 4))
        assertEquals(-1, reader.read(got, 0, 8))
        assertContentEquals(data, got)
        reader.close()
    }

    @Test
    fun onlyTheAskedPartIsAccepted() {
        for (range in
            listOf("bytes 2-3/8", "bytes 0-9/8", "bytes 1-0/8", "bytes x", "items 0-3/8")) {
            val http = FakeHttp { FakeReply(206, mapOf("content-range" to range), emptyList()) }
            assertFailsWith<InvalidRangeException>(range) {
                RangeReader(http, "https://example.test/a", emptyMap()).open(0L)
            }
        }
        // Without a range it can only be the start.
        val none = FakeHttp { FakeReply(206, mapOf("content-length" to "5"), emptyList()) }
        assertEquals(5L, RangeReader(none, "https://example.test/a", emptyMap()).open(0L))
        assertFailsWith<InvalidRangeException> {
            RangeReader(none, "https://example.test/a", emptyMap()).open(2L)
        }
        val twoLengths = FakeHttp {
            FakeReply(
                206,
                mapOf("content-range" to "bytes 0-3/8", "content-length" to "5"),
                emptyList(),
            )
        }
        assertFailsWith<InvalidRangeException> {
            RangeReader(twoLengths, "https://example.test/a", emptyMap()).open(0L)
        }
    }

    @Test
    fun aStartAtOrPastTheEnd() {
        fun open(status: Int, headers: Map<String, String>, from: Long) =
            RangeReader(
                    FakeHttp { FakeReply(status, headers, emptyList()) },
                    "https://example.test/a",
                    emptyMap(),
                )
                .open(from)
        assertEquals(0L, open(416, mapOf("content-range" to "bytes */500"), 500))
        assertEquals(0L, open(200, mapOf("content-length" to "300"), 300))
        for (headers in
            listOf(mapOf("content-range" to "bytes */500"), emptyMap())) assertFailsWith<
            PastEndException,
        > {
            open(416, headers, 600)
        }
        assertFailsWith<PastEndException> { open(200, mapOf("content-length" to "300"), 301) }
    }

    @Test
    fun theHeadersOfTheMediaNeverChooseTheRange() {
        var sent = emptyMap<String, String>()
        val http = FakeHttp {
            sent = it.headers
            FakeReply(206, mapOf("content-range" to "bytes 7-9/20"), emptyList())
        }
        val headers = mapOf("range" to "bytes=5-", "ACCEPT-ENCODING" to "gzip", "X-Test" to "1")
        assertEquals(3L, RangeReader(http, "https://example.test/a", headers).open(7L, 3L))
        val asked = mapOf("X-Test" to "1", "Range" to "bytes=7-9", "Accept-Encoding" to "identity")
        assertEquals(asked, sent)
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
