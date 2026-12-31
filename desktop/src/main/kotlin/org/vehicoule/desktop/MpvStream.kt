package org.vehicoule.desktop

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

private val CONTENT_RANGE = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
private val UNSATISFIABLE = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

internal data class StreamFailure(val problem: Problem, val expired: Boolean)

/** A remote file that mpv may open, by an address of our own. */
internal class StreamEntry(
    val id: String,
    val playerId: Long,
    val url: String,
    val headers: Map<String, String>,
    val http: Http,
    parentJob: Job?,
    val windowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
) {
    val uri: String = "${MpvStreams.SCHEME}://$id"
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
        // mpv asks again, at the change of song, for what it could not open early.
        failure.set(null)
        session.set(target)
        if (cancelled.get()) target.cancel()
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        job.cancel()
        session.get()?.cancel()
    }
}

/** One reading of the stream by mpv: a small window of bytes over one request after the other. */
internal class StreamSession(val entry: StreamEntry) : AutoCloseable {
    private val cancelled = AtomicBoolean(false)
    // mpv may open the song again after a first try that failed.
    private val job = SupervisorJob(entry.job)
    private val activeReply = AtomicReference<Reply?>(null)
    private val windowSize = entry.windowSize
    private var window: ByteArray? = null
    private var windowStart = 0L
    private var windowEnd = 0L
    private var position = 0L
    private var pendingChunk: ByteArray? = null
    private var pendingPos = 0
    private var totalSize = -1L
    private var expectedEnd = -1L
    /** One part of a size the server has not said: the next request tells if there is more. */
    private var partial = false
    private var seekable = false

    val isCancelled: Boolean
        get() = cancelled.get() || entry.isCancelled

    fun openInitial(): Boolean = openAt(0L)

    fun size(): Long = if (totalSize >= 0L) totalSize else Mpv.ERROR_UNSUPPORTED.toLong()

    fun seek(offset: Long): Long {
        if (isCancelled) return Mpv.ERROR_GENERIC.toLong()
        if (offset < 0L) return Mpv.ERROR_INVALID_PARAMETER.toLong()
        if (totalSize >= 0L && offset > totalSize) return Mpv.ERROR_GENERIC.toLong()
        if (offset !in windowStart..windowEnd) {
            // A sequential reply can only advance, so rewind it for older bytes.
            if (seekable) resetWindow(offset) else if (offset < windowStart) resetWindow(0L)
        }
        position = offset
        return position
    }

    /** Zero means the end for mpv, so it is only answered there. */
    fun read(buffer: MemorySegment, wanted: Long): Long {
        if (wanted <= 0L) return 0L
        while (!isCancelled) {
            if (position < windowEnd) return copyFromWindow(buffer, wanted)
            if (totalSize >= 0L && position >= totalSize) return 0L
            val pending = pendingChunk
            val reply = activeReply.get()
            when {
                pending != null -> {
                    // No more than asked, to keep what was read before.
                    val remaining = if (position > windowEnd) position - windowEnd else wanted
                    val room = minOf(remaining, windowSize.toLong()).toInt()
                    val step = minOf(pending.size - pendingPos, room)
                    appendToWindow(pending, pendingPos, step)
                    pendingPos += step
                    if (pendingPos >= pending.size) pendingChunk = null
                }
                reply == null -> if (!openAt(windowEnd)) return -1L
                windowEnd == expectedEnd -> endPart()
                !readNextChunk(reply) -> return -1L
            }
        }
        return -1L
    }

    /** The server may have sent less than the whole: then the next read asks for the rest. */
    private fun endPart() {
        closeActiveReply()
        if (totalSize < 0L && !partial) totalSize = windowEnd
    }

    private fun readNextChunk(reply: Reply): Boolean {
        val chunk =
            try {
                runCancellable { reply.read() }
            } catch (t: Throwable) {
                closeActiveReply()
                recordException(t)
                return false
            }
        if (chunk == null) {
            if (windowEnd >= expectedEnd) return true.also { endPart() }
            closeActiveReply()
            entry.recordFailure(Problem.UNAVAILABLE, expired = false)
            return false
        }
        // Never more than announced: the next part would be out of place.
        val room = if (expectedEnd >= 0L) expectedEnd - windowEnd else Long.MAX_VALUE
        pendingChunk = if (chunk.size > room) chunk.copyOf(room.toInt()) else chunk
        pendingPos = 0
        return true
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        job.cancel()
        // mpv may keep the stream for long without reading it, and never closes it before.
        closeActiveReply()
    }

    override fun close() {
        cancel()
        pendingChunk = null
        window = null
    }

    private fun resetWindow(offset: Long) {
        closeActiveReply()
        pendingChunk = null
        windowStart = offset
        windowEnd = offset
    }

    private fun acceptReply(reply: Reply, canSeek: Boolean): Boolean {
        seekable = canSeek
        activeReply.set(reply)
        // It may have been cancelled just before.
        if (isCancelled) closeActiveReply()
        return true
    }

    /** At the end of the window: what was read before stays in it. */
    private fun openAt(offset: Long): Boolean {
        if (isCancelled) return false
        closeActiveReply()
        pendingChunk = null
        expectedEnd = -1L
        partial = false
        var arrived: Reply? = null
        try {
            val headers = buildRequestHeaders(entry.headers, offset)
            runCancellable { arrived = entry.http.send(Request(entry.url, headers = headers)) }
        } catch (t: Throwable) {
            // It may have arrived just as the opening was cancelled.
            arrived?.let(::drop)
            recordException(t)
            return false
        }
        val reply = arrived ?: return false
        if (isCancelled) {
            drop(reply)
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
        drop(reply)
        entry.recordFailure(problem, expired)
        return false
    }

    private fun handlePartial(reply: Reply, offset: Long): Boolean {
        val match = reply.header("content-range")?.trim()?.let(CONTENT_RANGE::matchEntire)
        if (match != null) {
            val start = match.groupValues[1].toLongOrNull()
            val end = match.groupValues[2].toLongOrNull()
            val total = match.groupValues[3].toLongOrNull()
            if (start != offset || end == null || end < start || (total != null && end >= total)) {
                return failReply(reply, Problem.UNAVAILABLE, expired = false)
            }
            if (total != null) totalSize = total
            partial = total == null
            expectedEnd = end + 1L
        } else {
            if (offset != 0L) return failReply(reply, Problem.UNAVAILABLE, expired = false)
            applyContentLength(reply)
        }
        return acceptReply(reply, canSeek = true)
    }

    private fun handleOk(reply: Reply, offset: Long): Boolean {
        if (offset != 0L) return failReply(reply, Problem.UNAVAILABLE, expired = false)
        applyContentLength(reply)
        val canSeek = reply.header("accept-ranges")?.trim().equals("bytes", ignoreCase = true)
        return acceptReply(reply, canSeek)
    }

    private fun handleUnsatisfiable(reply: Reply, offset: Long): Boolean {
        if (offset < totalSize) return failReply(reply, Problem.UNAVAILABLE, expired = false)
        val total =
            reply
                .header("content-range")
                ?.trim()
                ?.let(UNSATISFIABLE::matchEntire)
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull()
        drop(reply)
        // Without a size, it is the end when all before was read.
        val readAllBefore = offset > windowStart && offset == windowEnd
        if (if (total != null) offset >= total else readAllBefore) {
            totalSize = total ?: offset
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
        activeReply.getAndSet(null)?.let(::drop)
    }

    /** Closing may take time, and the player would wait: never on the thread that asks. */
    private fun drop(reply: Reply) {
        Thread.startVirtualThread {
            // A cancelled read may still be on its way out.
            if (isCancelled) runBlocking { job.join() }
            quietly { reply.close() }
        }
    }

    private fun <T> runCancellable(block: suspend () -> T): T {
        if (isCancelled) throw CancellationException("stream cancelled")
        return runBlocking(job) { block() }
    }

    private fun recordException(t: Throwable) {
        if (isCancelled || t is CancellationException) return
        val reason = (t as? HttpFailed)?.reason
        entry.recordFailure(
            if (reason == HttpFailed.Reason.OFFLINE) Problem.OFFLINE else Problem.UNAVAILABLE,
            expired = reason == HttpFailed.Reason.BLOCKED,
        )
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
    headers[name] ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
