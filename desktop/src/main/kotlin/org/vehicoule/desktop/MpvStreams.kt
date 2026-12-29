package org.vehicoule.desktop

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandles
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

internal data class StreamFailure(val problem: Problem, val expired: Boolean)

/**
 * Feeds remote bytes to mpv through `mpv_stream_cb_add_ro`. Callbacks are static and live for the
 * lifetime of the process so GraalVM direct upcalls work and mpv can never call a freed stub.
 */
internal object MpvStreams {
    const val SCHEME = "vehicoule"
    const val DEFAULT_WINDOW_SIZE = 256 * 1024

    private val CONTENT_RANGE = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
    private val UNSATISFIABLE = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)
    private val nextId = AtomicLong(1)
    private val entries = ConcurrentHashMap<String, StreamEntry>()
    private val sessions = ConcurrentHashMap<Long, StreamSession>()

    internal class StreamEntry(
        val id: String,
        val playerId: Long,
        val url: String,
        val headers: Map<String, String>,
        val http: Http,
        parentJob: Job?,
        val windowSize: Int = DEFAULT_WINDOW_SIZE,
    ) {
        val uri: String = "$SCHEME://$id"
        val job = SupervisorJob(parentJob)
        private val cancelled = AtomicBoolean(false)
        private val failure = AtomicReference<StreamFailure?>(null)
        private val session = AtomicReference<StreamSession?>(null)

        val isCancelled: Boolean
            get() = cancelled.get()

        fun failure(): StreamFailure? = failure.get()

        fun recordFailure(problem: Problem, expired: Boolean) {
            if (!cancelled.get()) failure.compareAndSet(null, StreamFailure(problem, expired))
        }

        fun attach(target: StreamSession) {
            session.set(target)
            if (cancelled.get()) target.cancel()
        }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            job.cancel()
            session.get()?.cancel()
        }
    }

    fun newPlayerId(): Long = nextId.getAndIncrement()

    fun register(
        playerId: Long,
        media: Media,
        parentJob: Job?,
        windowSize: Int = DEFAULT_WINDOW_SIZE,
    ): StreamEntry {
        val http = requireNotNull(media.http) { "Remote media requires Http" }
        val id = nextId.getAndIncrement().toString()
        return StreamEntry(id, playerId, media.location, media.headers, http, parentJob, windowSize)
            .also { entries[id] = it }
    }

    fun cancel(entryId: String) {
        entries[entryId]?.cancel()
    }

    fun unregister(entryId: String) {
        entries.remove(entryId)?.cancel()
    }

    fun cancelPlayer(playerId: Long) {
        entries.values.forEach { if (it.playerId == playerId) it.cancel() }
        sessions.values.forEach { if (it.entry.playerId == playerId) it.cancel() }
    }

    /** Called only after `mpv_terminate_destroy` has returned. */
    fun removePlayer(playerId: Long) {
        entries.entries.removeIf { (_, e) -> (e.playerId == playerId).also { if (it) e.cancel() } }
        sessions.entries.removeIf { (_, s) ->
            (s.entry.playerId == playerId).also { if (it) quietly { s.close() } }
        }
    }

    internal fun entryCountForTest(playerId: Long) =
        entries.values.count { it.playerId == playerId }

    internal fun sessionCountForTest(playerId: Long) =
        sessions.values.count { it.entry.playerId == playerId }

    private fun stub(name: String, type: FunctionDescriptor): MemorySegment {
        val target =
            MethodHandles.lookup().findStatic(MpvStreams::class.java, name, type.toMethodType())
        return Mpv.linker.upcallStub(target, type, Arena.global())
    }

    val open: MemorySegment by lazy {
        stub("onOpen", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS))
    }
    private val read by lazy {
        stub("onRead", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG))
    }
    private val seek by lazy {
        stub("onSeek", FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG))
    }
    private val size by lazy { stub("onSize", FunctionDescriptor.of(JAVA_LONG, ADDRESS)) }
    private val close by lazy { stub("onClose", FunctionDescriptor.ofVoid(ADDRESS)) }
    private val cancel by lazy { stub("onCancel", FunctionDescriptor.ofVoid(ADDRESS)) }

    private inline fun <T> guard(fallback: T, block: () -> T): T =
        try {
            block()
        } catch (_: Throwable) {
            fallback
        }

    @JvmStatic
    fun onOpen(userData: MemorySegment, uriPtr: MemorySegment, infoPtr: MemorySegment): Int =
        guard(Mpv.ERROR_LOADING_FAILED) { openStream(userData, uriPtr, infoPtr) }

    @JvmStatic
    fun onRead(cookie: MemorySegment, buffer: MemorySegment, wanted: Long): Long =
        guard(-1L) { sessions[cookie.address()]?.read(buffer, wanted) ?: -1L }

    @JvmStatic
    fun onSeek(cookie: MemorySegment, offset: Long): Long =
        guard(Mpv.ERROR_GENERIC.toLong()) {
            sessions[cookie.address()]?.seek(offset) ?: Mpv.ERROR_GENERIC.toLong()
        }

    @JvmStatic
    fun onSize(cookie: MemorySegment): Long =
        guard(Mpv.ERROR_UNSUPPORTED.toLong()) {
            sessions[cookie.address()]?.size() ?: Mpv.ERROR_UNSUPPORTED.toLong()
        }

    @JvmStatic
    fun onClose(cookie: MemorySegment) = quietly { sessions.remove(cookie.address())?.close() }

    @JvmStatic
    fun onCancel(cookie: MemorySegment) = quietly { sessions[cookie.address()]?.cancel() }

    private fun openStream(
        userData: MemorySegment,
        uriPtr: MemorySegment,
        infoPtr: MemorySegment,
    ): Int {
        if (uriPtr == MemorySegment.NULL || infoPtr == MemorySegment.NULL)
            return Mpv.ERROR_LOADING_FAILED
        val id = Mpv.readCString(uriPtr, 4096).removePrefix("$SCHEME://")
        val entry = entries[id] ?: return Mpv.ERROR_LOADING_FAILED
        if (entry.playerId != userData.address() || entry.isCancelled)
            return Mpv.ERROR_LOADING_FAILED
        val session = StreamSession(entry)
        entry.attach(session)
        if (!session.openInitial() || session.isCancelled) {
            quietly { session.close() }
            return Mpv.ERROR_LOADING_FAILED
        }
        val cookieId = nextId.getAndIncrement()
        sessions[cookieId] = session
        if (session.isCancelled) {
            sessions.remove(cookieId)?.let { quietly { it.close() } }
            return Mpv.ERROR_LOADING_FAILED
        }
        val fields = infoPtr.reinterpret(48)
        fields.set(ADDRESS, 0L, MemorySegment.ofAddress(cookieId))
        fields.set(ADDRESS, 8L, read)
        fields.set(ADDRESS, 16L, seek)
        fields.set(ADDRESS, 24L, size)
        fields.set(ADDRESS, 32L, close)
        fields.set(ADDRESS, 40L, cancel)
        return 0
    }

    internal class StreamSession(val entry: StreamEntry) : AutoCloseable {
        private val cancelled = AtomicBoolean(false)
        @Volatile private var activeReply: Reply? = null
        private val windowSize = entry.windowSize
        private var window: ByteArray? = null
        private var windowStart = 0L
        private var windowEnd = 0L
        private var position = 0L
        private var pendingChunk: ByteArray? = null
        private var pendingPos = 0
        private var totalSize = -1L
        private var expectedEnd = -1L
        private var seekable = false

        val isCancelled: Boolean
            get() = cancelled.get() || entry.isCancelled

        fun openInitial(): Boolean = openAt(0L)

        fun size(): Long = if (totalSize >= 0L) totalSize else Mpv.ERROR_UNSUPPORTED.toLong()

        fun seek(offset: Long): Long {
            if (isCancelled) return Mpv.ERROR_GENERIC.toLong()
            if (offset < 0L) return Mpv.ERROR_INVALID_PARAMETER.toLong()
            if (totalSize >= 0L && offset > totalSize) return Mpv.ERROR_GENERIC.toLong()
            if (offset == position) return position
            val hasOpen = activeReply != null || pendingChunk != null
            if (offset in windowStart until windowEnd || (offset == windowEnd && hasOpen)) {
                position = offset
                return position
            }
            if (totalSize >= 0L && offset == totalSize) {
                resetWindow(offset)
                return position
            }
            if (!seekable && offset != 0L) return Mpv.ERROR_UNSUPPORTED.toLong()
            // Reopen lazily on the next read so probing seeks coalesce.
            resetWindow(offset)
            return position
        }

        fun read(buffer: MemorySegment, wanted: Long): Long {
            if (isCancelled) return -1L
            if (wanted <= 0L || (totalSize >= 0L && position >= totalSize)) return 0L
            if (position < windowEnd) return copyFromWindow(buffer, wanted)

            while (!isCancelled) {
                val pending = pendingChunk
                if (pending != null && pendingPos < pending.size) {
                    val step =
                        minOf(pending.size - pendingPos, minOf(wanted, windowSize.toLong()).toInt())
                    appendToWindow(pending, pendingPos, step)
                    pendingPos += step
                    if (pendingPos >= pending.size) {
                        pendingChunk = null
                        pendingPos = 0
                    }
                    return copyFromWindow(buffer, wanted)
                }
                val reply = activeReply
                if (reply == null) {
                    if (!openAt(position)) return -1L
                    if (totalSize >= 0L && position >= totalSize) return 0L
                    continue
                }
                val chunk =
                    readNextChunk(reply)
                        ?: return if (isCancelled || entry.failure() != null) -1L else 0L
                if (chunk.isNotEmpty()) {
                    pendingChunk = chunk
                    pendingPos = 0
                }
            }
            return -1L
        }

        private fun readNextChunk(reply: Reply): ByteArray? {
            val chunk =
                try {
                    runCancellable { reply.read() }
                } catch (_: CancellationException) {
                    closeActiveReply()
                    return null
                } catch (t: Throwable) {
                    closeActiveReply()
                    recordException(t)
                    return null
                }
            if (chunk == null) {
                closeActiveReply()
                if (expectedEnd >= 0L && windowEnd < expectedEnd) {
                    entry.recordFailure(Problem.UNAVAILABLE, expired = false)
                } else if (totalSize < 0L) {
                    totalSize = windowEnd
                }
            }
            return chunk
        }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            entry.job.cancel()
            activeReply?.let { quietly { it.close() } }
        }

        override fun close() {
            cancel()
            closeActiveReply()
            pendingChunk = null
            window = null
        }

        private fun resetWindow(offset: Long) {
            closeActiveReply()
            pendingChunk = null
            pendingPos = 0
            setCursor(offset)
        }

        private fun setCursor(offset: Long) {
            windowStart = offset
            windowEnd = offset
            position = offset
        }

        private fun acceptReply(reply: Reply, offset: Long, canSeek: Boolean): Boolean {
            seekable = canSeek
            setCursor(offset)
            activeReply = reply
            return true
        }

        private fun openAt(offset: Long): Boolean {
            if (isCancelled) return false
            closeActiveReply()
            pendingChunk = null
            expectedEnd = -1L
            val reply =
                try {
                    val headers = buildRequestHeaders(entry.headers, offset)
                    runCancellable { entry.http.send(Request(url = entry.url, headers = headers)) }
                } catch (_: CancellationException) {
                    return false
                } catch (t: Throwable) {
                    recordException(t)
                    return false
                }
            if (isCancelled) {
                quietly { reply.close() }
                return false
            }
            return when (reply.status) {
                206 -> handlePartial(reply, offset)
                200 -> handleOk(reply, offset)
                416 -> handleUnsatisfiable(reply, offset)
                401,
                403,
                410 -> failReply(reply, Problem.UNAVAILABLE, expired = true)
                404 -> failReply(reply, Problem.NOT_FOUND, expired = false)
                429 -> failReply(reply, Problem.TOO_MANY_REQUESTS, expired = false)
                else -> failReply(reply, Problem.UNAVAILABLE, expired = false)
            }
        }

        private fun failReply(reply: Reply, problem: Problem, expired: Boolean): Boolean {
            quietly { reply.close() }
            entry.recordFailure(problem, expired)
            return false
        }

        private fun handlePartial(reply: Reply, offset: Long): Boolean {
            val match = reply.header("content-range")?.trim()?.let(CONTENT_RANGE::matchEntire)
            if (match != null) {
                val start = match.groupValues[1].toLongOrNull()
                val end = match.groupValues[2].toLongOrNull()
                val total = match.groupValues[3].toLongOrNull()
                if (start == null || end == null || start != offset || end < start) {
                    return failReply(reply, Problem.UNAVAILABLE, expired = false)
                }
                if (total != null && total >= 0L) totalSize = total
                expectedEnd = end + 1L
            } else {
                if (offset != 0L) return failReply(reply, Problem.UNAVAILABLE, expired = false)
                applyContentLength(reply)
            }
            return acceptReply(reply, offset, canSeek = true)
        }

        private fun handleOk(reply: Reply, offset: Long): Boolean {
            if (offset != 0L) return failReply(reply, Problem.UNAVAILABLE, expired = false)
            applyContentLength(reply)
            val canSeek = reply.header("accept-ranges")?.trim().equals("bytes", ignoreCase = true)
            return acceptReply(reply, 0L, canSeek)
        }

        private fun handleUnsatisfiable(reply: Reply, offset: Long): Boolean {
            val total =
                reply
                    .header("content-range")
                    ?.trim()
                    ?.let(UNSATISFIABLE::matchEntire)
                    ?.groupValues
                    ?.get(1)
                    ?.toLongOrNull()
            quietly { reply.close() }
            if (total != null && offset >= total) {
                totalSize = total
                setCursor(offset)
                return true
            }
            entry.recordFailure(Problem.UNAVAILABLE, expired = false)
            return false
        }

        private fun applyContentLength(reply: Reply) {
            reply
                .header("content-length")
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it >= 0L }
                ?.let {
                    totalSize = it
                    expectedEnd = it
                }
        }

        private fun appendToWindow(src: ByteArray, srcOffset: Int, length: Int) {
            val buf = window ?: ByteArray(windowSize).also { window = it }
            val dstIdx = (windowEnd % windowSize).toInt()
            val first = minOf(length, windowSize - dstIdx)
            System.arraycopy(src, srcOffset, buf, dstIdx, first)
            if (length > first) System.arraycopy(src, srcOffset + first, buf, 0, length - first)
            windowEnd += length
            if (windowEnd - windowStart > windowSize) windowStart = windowEnd - windowSize
        }

        private fun copyFromWindow(buffer: MemorySegment, wanted: Long): Long {
            val buf = window ?: return -1L
            val available = minOf(wanted, windowEnd - position).toInt()
            val dst = buffer.reinterpret(available.toLong())
            val startIdx = (position % windowSize).toInt()
            val first = minOf(available, windowSize - startIdx)
            MemorySegment.copy(buf, startIdx, dst, JAVA_BYTE, 0L, first)
            if (available > first) {
                MemorySegment.copy(buf, 0, dst, JAVA_BYTE, first.toLong(), available - first)
            }
            position += available
            return available.toLong()
        }

        private fun closeActiveReply() {
            val reply = activeReply
            activeReply = null
            if (reply != null) quietly { reply.close() }
        }

        private fun <T> runCancellable(block: suspend () -> T): T {
            if (isCancelled) throw CancellationException("stream cancelled")
            return runBlocking(entry.job) { block() }
        }

        private fun recordException(t: Throwable) {
            if (isCancelled) return
            val problem =
                if (t is HttpFailed && t.reason == HttpFailed.Reason.OFFLINE) Problem.OFFLINE
                else Problem.UNAVAILABLE
            entry.recordFailure(problem, expired = false)
        }
    }

    internal fun buildRequestHeaders(mediaHeaders: Map<String, String>, offset: Long) = buildMap {
        for ((k, v) in mediaHeaders) {
            if (!k.equals("range", true) && !k.equals("accept-encoding", true)) put(k, v)
        }
        put("Range", "bytes=$offset-")
        put("Accept-Encoding", "identity")
    }

    private fun Reply.header(name: String): String? =
        headers[name]
            ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Ignored during teardown or native callbacks.
    }
}
