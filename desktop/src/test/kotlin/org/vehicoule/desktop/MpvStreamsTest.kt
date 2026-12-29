package org.vehicoule.desktop

import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

class MpvStreamsTest {

    @Test
    fun headersAlwaysIncludeRangeFromZeroIdentityAndMediaHeaders() {
        val requests = CopyOnWriteArrayList<Request>()
        val data = ByteArray(1024) { (it % 251).toByte() }
        val http = RangeHttp(data, requests = requests)
        val playerId = MpvStreams.newPlayerId()
        val media =
            Media(
                location = "https://example.invalid/track.wav",
                headers =
                    mapOf(
                        "X-Custom" to "abc",
                        "Range" to "bytes=99-100",
                        "Accept-Encoding" to "gzip",
                    ),
                http = http,
            )
        val entry = MpvStreams.register(playerId, media, Job())
        try {
            val session = MpvStreams.StreamSession(entry)
            assertTrue(session.openInitial())
            assertEquals(1024L, session.size())
            assertEquals(1, requests.size)
            val headers = requests[0].headers
            assertEquals("bytes=0-", headers["Range"])
            assertEquals("identity", headers["Accept-Encoding"])
            assertEquals("abc", headers["X-Custom"])
            session.close()
        } finally {
            MpvStreams.removePlayer(playerId)
        }
    }

    @Test
    fun slidingWindowServesInWindowSeeksWithoutNewRequestAndReopensOutside() {
        val requests = CopyOnWriteArrayList<Request>()
        val data = ByteArray(64 * 1024) { (it * 31 % 256).toByte() }
        val http = RangeHttp(data, chunkSize = 4096, requests = requests)
        val playerId = MpvStreams.newPlayerId()
        val entry =
            MpvStreams.register(
                playerId,
                Media("https://example.invalid/big.wav", http = http),
                Job(),
                windowSize = 8 * 1024,
            )
        try {
            val session = MpvStreams.StreamSession(entry)
            assertTrue(session.openInitial())
            assertEquals(1, requests.size)

            Arena.ofConfined().use { arena ->
                val buf = arena.allocate(4096)

                // Read 12 KB sequentially; window keeps the last 8 KB [4096, 12288).
                val readAll = ByteArray(12 * 1024)
                var got = 0
                while (got < readAll.size) {
                    val n = session.read(buf, minOf(4096L, (readAll.size - got).toLong())).toInt()
                    assertTrue(n > 0)
                    for (i in 0 until n) readAll[got + i] = buf.get(JAVA_BYTE, i.toLong())
                    got += n
                }
                assertContentEquals(data.copyOfRange(0, 12 * 1024), readAll)
                assertEquals(1, requests.size)

                // Seek inside window [4096, 12288): served from memory, no new HTTP request.
                assertEquals(6000L, session.seek(6000L))
                val n1 = session.read(buf, 512L).toInt()
                assertEquals(512, n1)
                val slice1 = ByteArray(n1) { buf.get(JAVA_BYTE, it.toLong()) }
                assertContentEquals(data.copyOfRange(6000, 6512), slice1)
                assertEquals(1, requests.size)

                // Seek before windowStart (0 < 4096): opens a new Range request.
                assertEquals(0L, session.seek(0L))
                val n2 = session.read(buf, 256L).toInt()
                assertEquals(256, n2)
                val slice2 = ByteArray(n2) { buf.get(JAVA_BYTE, it.toLong()) }
                assertContentEquals(data.copyOfRange(0, 256), slice2)
                assertEquals(2, requests.size)
                assertEquals("bytes=0-", requests[1].headers["Range"])

                // Seek forward outside window (40000): opens a new Range request at 40000.
                assertEquals(40_000L, session.seek(40_000L))
                val n3 = session.read(buf, 1024L).toInt()
                assertEquals(1024, n3)
                val slice3 = ByteArray(n3) { buf.get(JAVA_BYTE, it.toLong()) }
                assertContentEquals(data.copyOfRange(40_000, 41_024), slice3)
                assertEquals(3, requests.size)
                assertEquals("bytes=40000-", requests[2].headers["Range"])
            }
            session.close()
        } finally {
            MpvStreams.removePlayer(playerId)
        }
    }

    @Test
    fun mapsHttpStatusesAndOfflineErrors() {
        val cases =
            listOf(
                401 to StreamFailure(Problem.UNAVAILABLE, expired = true),
                403 to StreamFailure(Problem.UNAVAILABLE, expired = true),
                410 to StreamFailure(Problem.UNAVAILABLE, expired = true),
                404 to StreamFailure(Problem.NOT_FOUND, expired = false),
                429 to StreamFailure(Problem.TOO_MANY_REQUESTS, expired = false),
                500 to StreamFailure(Problem.UNAVAILABLE, expired = false),
            )
        for ((status, expected) in cases) {
            val playerId = MpvStreams.newPlayerId()
            val http = fakeHttp {
                object : Reply {
                    override val status = status
                    override val headers = emptyMap<String, String>()

                    override suspend fun read(): ByteArray? = null

                    override fun close() = Unit
                }
            }
            val entry =
                MpvStreams.register(
                    playerId,
                    Media("https://example.invalid/s$status", http = http),
                    Job(),
                )
            try {
                val session = MpvStreams.StreamSession(entry)
                assertFalse(session.openInitial())
                assertEquals(expected, entry.failure(), "status=$status")
                session.close()
            } finally {
                MpvStreams.removePlayer(playerId)
            }
        }

        val playerId = MpvStreams.newPlayerId()
        val offlineHttp = fakeHttp { throw HttpFailed(HttpFailed.Reason.OFFLINE) }
        val entry =
            MpvStreams.register(
                playerId,
                Media("https://example.invalid/offline", http = offlineHttp),
                Job(),
            )
        try {
            val session = MpvStreams.StreamSession(entry)
            assertFalse(session.openInitial())
            assertEquals(StreamFailure(Problem.OFFLINE, expired = false), entry.failure())
            session.close()
        } finally {
            MpvStreams.removePlayer(playerId)
        }
    }

    @Test
    fun cancelUnblocksWaitingReadAtOnce() {
        val readEntered = CountDownLatch(1)
        val never = CompletableDeferred<ByteArray?>()
        val http = fakeHttp {
            object : Reply {
                override val status = 206
                override val headers = mapOf("content-range" to "bytes 0-999/1000")

                override suspend fun read(): ByteArray? {
                    readEntered.countDown()
                    return never.await()
                }

                override fun close() = Unit
            }
        }
        val playerId = MpvStreams.newPlayerId()
        val entry =
            MpvStreams.register(
                playerId,
                Media("https://example.invalid/hang", http = http),
                Job(),
            )
        try {
            val session = MpvStreams.StreamSession(entry)
            entry.attach(session)
            assertTrue(session.openInitial())

            val result = java.util.concurrent.atomic.AtomicLong(0L)
            val reader = Thread {
                Arena.ofConfined().use { arena ->
                    val buf = arena.allocate(1024)
                    result.set(session.read(buf, 1024L))
                }
            }
            reader.start()
            assertTrue(readEntered.await(2, TimeUnit.SECONDS))

            val startNs = System.nanoTime()
            session.cancel()
            reader.join(2_000)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertFalse(reader.isAlive, "reader thread stayed blocked")
            assertEquals(-1L, result.get())
            assertTrue(elapsedMs < 500L, "cancel took ${elapsedMs}ms")
            assertEquals(null, entry.failure())
            session.close()
        } finally {
            MpvStreams.removePlayer(playerId)
        }
    }

    @Test
    fun reachabilityMetadataCoversAllStreamUpcalls() {
        val stream =
            MpvStreams::class
                .java
                .classLoader
                .getResourceAsStream(
                    "META-INF/native-image/org.vehicoule/mpv/reachability-metadata.json",
                )
        assertNotNull(stream, "reachability-metadata.json missing on classpath")
        val text = stream.bufferedReader().use { it.readText() }
        for (method in listOf("onOpen", "onRead", "onSeek", "onSize", "onClose", "onCancel")) {
            assertTrue("\"$method\"" in text, "missing upcall metadata for $method")
        }
    }
}

internal fun fakeHttp(block: suspend (Request) -> Reply): Http =
    object : Http {
        override suspend fun send(request: Request): Reply = block(request)
    }

internal class RangeHttp(
    private val data: ByteArray,
    private val chunkSize: Int = 16 * 1024,
    private val requests: MutableList<Request>? = null,
) : Http {
    private val rangeRegex = Regex("""bytes=(\d+)-(\d*)""")

    override suspend fun send(request: Request): Reply {
        requests?.add(request)
        val range = request.headers["Range"]?.let { rangeRegex.matchEntire(it.trim()) }
        val start = range?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (start >= data.size.toLong()) {
            return object : Reply {
                override val status = 416
                override val headers = mapOf("content-range" to "bytes */${data.size}")

                override suspend fun read(): ByteArray? = null

                override fun close() = Unit
            }
        }
        val end =
            range
                ?.groupValues
                ?.get(2)
                ?.takeIf { it.isNotEmpty() }
                ?.toLongOrNull()
                ?.coerceAtMost(
                    data.size - 1L,
                ) ?: (data.size - 1L)
        return object : Reply {
            override val status = 206
            override val headers =
                mapOf(
                    "content-range" to "bytes $start-$end/${data.size}",
                    "content-length" to "${end - start + 1}",
                )
            private var cursor = start.toInt()
            private val limit = (end + 1L).toInt()

            override suspend fun read(): ByteArray? {
                if (cursor >= limit) return null
                val next = minOf(cursor + chunkSize, limit)
                val out = data.copyOfRange(cursor, next)
                cursor = next
                return out
            }

            override fun close() = Unit
        }
    }
}
