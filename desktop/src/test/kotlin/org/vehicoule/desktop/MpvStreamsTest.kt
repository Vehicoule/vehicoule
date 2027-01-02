package org.vehicoule.desktop

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.ReadFailure
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

class MpvStreamsTest {

    @Test
    fun `a server without ranges supports forward and backward seeks outside the window`() {
        val ranges = mutableListOf<String?>()
        val size = MpvStreams.DEFAULT_WINDOW_SIZE + 100
        val http = fakeHttp {
            ranges += it.headers["Range"]
            var from = 0
            reply(200, mapOf("content-length" to "$size")) {
                if (from == size) null
                else ByteArray(minOf(4096, size - from)) { (from++ % 251).toByte() }
            }
        }
        withStream(http) { _, session ->
            assertTrue(session.openInitial())
            assertEquals(0L, session.seek(0))
            Arena.ofConfined().use { arena ->
                val buffer = arena.allocate(1)
                for (offset in listOf(size - 5L, 7L)) {
                    assertEquals(offset, session.seek(offset))
                    assertEquals(1L, session.read(buffer, 1))
                    assertEquals((offset % 251).toByte(), buffer.get(JAVA_BYTE, 0))
                }
            }
            assertEquals(listOf<String?>("bytes=0-", "bytes=7-"), ranges)
        }
    }

    @Test
    fun `a rejected range before the announced end fails without shrinking the file`() {
        val http = fakeHttp {
            if (it.headers["Range"] != "bytes=0-") return@fakeHttp reply(416)
            reply(206, mapOf("content-range" to "bytes 0-9/30")) { ByteArray(10) }
        }
        withStream(http) { entry, session ->
            assertTrue(session.openInitial())
            Arena.ofConfined().use { arena ->
                val buffer = arena.allocate(10)
                assertEquals(10L, session.read(buffer, 10))
                assertEquals(-1L, session.read(buffer, 10))
            }
            assertEquals(30L, session.size())
            assertEquals(ReadFailure(Problem.UNAVAILABLE, expired = false), entry.failure())
        }
    }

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
        val entry = MpvStreams.register(playerId, media)
        try {
            val session = StreamSession(entry)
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
                windowSize = 8 * 1024,
            )
        try {
            val session = StreamSession(entry)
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

                // Seek forward outside window (40960): opens a new Range request at 40960.
                assertEquals(40_960L, session.seek(40_960L))
                val n3 = session.read(buf, 1024L).toInt()
                assertEquals(1024, n3)
                val slice3 = ByteArray(n3) { buf.get(JAVA_BYTE, it.toLong()) }
                assertContentEquals(data.copyOfRange(40_960, 41_984), slice3)
                assertEquals(3, requests.size)
                assertEquals("bytes=40960-", requests[2].headers["Range"])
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
                401 to ReadFailure(Problem.UNAVAILABLE, expired = true),
                403 to ReadFailure(Problem.UNAVAILABLE, expired = true),
                410 to ReadFailure(Problem.UNAVAILABLE, expired = true),
                404 to ReadFailure(Problem.NOT_FOUND, expired = false),
                429 to ReadFailure(Problem.TOO_MANY_REQUESTS, expired = false),
                500 to ReadFailure(Problem.UNAVAILABLE, expired = false),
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
                )
            try {
                val session = StreamSession(entry)
                assertFalse(session.openInitial())
                assertEquals(expected, entry.failure(), "status=$status")
                session.close()
            } finally {
                MpvStreams.removePlayer(playerId)
            }
        }

        val failures =
            listOf(
                HttpFailed.Reason.OFFLINE to ReadFailure(Problem.OFFLINE, expired = false),
                HttpFailed.Reason.BLOCKED to ReadFailure(Problem.UNAVAILABLE, expired = true),
                HttpFailed.Reason.TIMEOUT to ReadFailure(Problem.UNAVAILABLE, expired = false),
            )
        for ((reason, expected) in failures) {
            withStream(fakeHttp { throw HttpFailed(reason) }) { entry, session ->
                assertFalse(session.openInitial())
                assertEquals(expected, entry.failure(), "reason=$reason")
            }
        }
    }

    private fun withStream(
        http: Http,
        block: (StreamEntry, StreamSession) -> Unit,
    ) {
        val playerId = MpvStreams.newPlayerId()
        try {
            val media = Media("https://example.invalid/song", http = http)
            val entry = MpvStreams.register(playerId, media)
            StreamSession(entry).use { block(entry, it) }
        } finally {
            MpvStreams.removePlayer(playerId)
        }
    }

    private fun StreamSession.readAll(): List<Byte> =
        Arena.ofConfined().use { arena ->
            val buffer = arena.allocate(16)
            buildList {
                while (true) {
                    val n = read(buffer, 16)
                    assertTrue(n >= 0, "read failed after $size bytes")
                    if (n == 0L) break
                    for (i in 0 until n) add(buffer.get(JAVA_BYTE, i))
                }
            }
        }

    @Test
    fun `short parts are joined until the announced size`() {
        val data = ByteArray(30) { it.toByte() }
        // The second server sends more than it said.
        for (extra in listOf(0, 3)) {
            val ranges = mutableListOf<String?>()
            val http = fakeHttp { request ->
                val range = request.headers["Range"].also { ranges += it }!!
                val from = range.filter(Char::isDigit).toInt()
                val pieces = mutableListOf(data.copyOfRange(from, minOf(from + 10 + extra, 30)))
                reply(206, mapOf("content-range" to "bytes $from-${from + 9}/30")) {
                    pieces.removeFirstOrNull()
                }
            }
            withStream(http) { entry, session ->
                assertTrue(session.openInitial())
                assertEquals(data.toList(), session.readAll())
                assertEquals(listOf<String?>("bytes=0-", "bytes=10-", "bytes=20-"), ranges)
                assertEquals(null, entry.failure())
            }
        }
    }

    @Test
    fun `parts of an unknown size are read until the server has no more`() {
        val data = ByteArray(30) { it.toByte() }
        for (end in listOf(mapOf("content-range" to "bytes */30"), emptyMap())) {
            val http = fakeHttp { request ->
                val from = request.headers["Range"]!!.filter(Char::isDigit).toInt()
                if (from >= 30) return@fakeHttp reply(416, end)
                val pieces = mutableListOf(data.copyOfRange(from, from + 10))
                reply(206, mapOf("content-range" to "bytes $from-${from + 9}/*")) {
                    pieces.removeFirstOrNull()
                }
            }
            withStream(http) { entry, session ->
                assertTrue(session.openInitial())
                assertEquals(data.toList(), session.readAll())
                assertEquals(null, entry.failure())
            }
        }
    }

    @Test
    fun `cancelling never waits for an answer to close, which closes once`() {
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val closed = CountDownLatch(1)
        val http = fakeHttp {
            reply(
                206,
                mapOf("content-range" to "bytes 0-9/10"),
                onClose = {
                    closes.incrementAndGet()
                    Thread.sleep(300)
                    closed.countDown()
                },
            )
        }
        withStream(http) { entry, session ->
            assertTrue(session.openInitial())
            val start = System.nanoTime()
            entry.cancel()
            session.close()
            session.close()
            assertTrue(System.nanoTime() - start < 100_000_000L)
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertEquals(1, closes.get())
        }
    }

    @Test
    fun `a part shorter than its own range is a cut`() {
        val http = fakeHttp {
            val pieces = mutableListOf(ByteArray(5))
            reply(206, mapOf("content-range" to "bytes 0-9/30")) { pieces.removeFirstOrNull() }
        }
        withStream(http) { entry, session ->
            assertTrue(session.openInitial())
            Arena.ofConfined().use { arena ->
                val buffer = arena.allocate(16)
                assertEquals(5, session.read(buffer, 16))
                assertEquals(-1, session.read(buffer, 16))
            }
            assertEquals(ReadFailure(Problem.UNAVAILABLE, expired = false), entry.failure())
        }
    }

    @Test
    fun `an answer that arrives while opening is cancelled is closed`() {
        lateinit var opening: StreamEntry
        val closed = CountDownLatch(1)
        val http = fakeHttp {
            opening.cancel()
            reply(206, mapOf("content-range" to "bytes 0-9/10"), onClose = closed::countDown)
        }
        withStream(http) { entry, session ->
            opening = entry
            assertFalse(session.openInitial())
            assertTrue(closed.await(5, TimeUnit.SECONDS))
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
            )
        try {
            val session = StreamSession(entry)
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
    fun `the native app knows every callback`() {
        val path = "META-INF/native-image/org.vehicoule/mpv/reachability-metadata.json"
        val json = javaClass.classLoader.getResource(path)!!.readText()
        val callbacks =
            MpvStreams::class.java.declaredMethods.filter { it.name.matches(Regex("on[A-Z]\\w+")) }
        assertEquals(6, callbacks.size)
        assertEquals(emptyList(), callbacks.filterNot { it.isDirectUpcallIn(json) })
        // Its name alone, in the other lists, is not enough.
        for (method in callbacks) {
            val without =
                json
                    .replaceAfter("directUpcalls", "")
                    .plus(
                        json
                            .substringAfter("directUpcalls")
                            .replace("\"${method.name}\"", "\"other\""),
                    )
            assertEquals(listOf(method), callbacks.filterNot { it.isDirectUpcallIn(without) })
        }
    }

    private fun Method.isDirectUpcallIn(json: String): Boolean {
        fun Class<*>.c() =
            when (this) {
                MemorySegment::class.java -> "void*"
                Long::class.java -> "longlong"
                else -> name
            }
        val types = parameterTypes.joinToString(",") { "\"${it.c()}\"" }
        val entry =
            """{"class":"${declaringClass.name}","method":"$name",""" +
                """"returnType":"${returnType.c()}","parameterTypes":[$types]}"""
        return entry in json.filterNot(Char::isWhitespace).substringAfter("\"directUpcalls\":[")
    }

    @Test
    fun seekKeepsTheSizeAnnouncedBeforeReopening() {
        val http = fakeHttp {
            when (it.headers["Range"]) {
                "bytes=0-" -> reply(206, mapOf("content-range" to "bytes 0-9/30")) { ByteArray(10) }
                "bytes=20-" -> reply(416, mapOf("content-range" to "bytes */20"))
                else -> error("Unexpected range")
            }
        }
        val player = MpvStreams.newPlayerId()
        try {
            val entry = MpvStreams.register(player, Media("https://example.invalid/a", http = http))
            StreamSession(entry).use { session ->
                entry.attach(session)
                assertTrue(session.openInitial())
                assertEquals(30L, session.size())
                assertEquals(20L, session.seek(20))
                Arena.ofConfined().use { arena ->
                    assertEquals(
                        -1L,
                        session.read(arena.allocate(1), 1),
                        "Missing suffix is an error",
                    )
                }
                assertEquals(30L, session.size())
                assertEquals(ReadFailure(Problem.UNAVAILABLE), entry.failure())
            }
        } finally {
            MpvStreams.removePlayer(player)
        }
    }
}
