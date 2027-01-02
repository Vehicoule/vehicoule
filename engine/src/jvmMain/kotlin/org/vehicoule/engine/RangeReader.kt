package org.vehicoule.engine

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Problem

private val RANGE = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
private val PAST_END = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

/** What a track that cannot be read says. [expired]: a new address may work. */
data class ReadFailure(val problem: Problem, val expired: Boolean = false)

class HttpFailedIoException(val failed: HttpFailed) : IOException(failed.reason.name, failed)

class HttpStatusIoException(val status: Int) : IOException("HTTP $status")

/** The answer is not the part that was asked. */
class InvalidRangeException(detail: String) : IOException(detail)

/** What was asked starts after the end. */
class PastEndException : IOException("Past the end")

/** Null when [error] is not one of a [RangeReader]. */
fun readFailure(error: Throwable): ReadFailure? =
    when (error) {
        is HttpStatusIoException ->
            when (error.status) {
                401,
                403,
                410 -> ReadFailure(Problem.UNAVAILABLE, expired = true)
                404 -> ReadFailure(Problem.NOT_FOUND)
                429 -> ReadFailure(Problem.TOO_MANY_REQUESTS)
                else -> ReadFailure(Problem.UNAVAILABLE)
            }
        is HttpFailedIoException ->
            when (error.failed.reason) {
                HttpFailed.Reason.OFFLINE -> ReadFailure(Problem.OFFLINE)
                HttpFailed.Reason.BLOCKED -> ReadFailure(Problem.UNAVAILABLE, expired = true)
                else -> ReadFailure(Problem.UNAVAILABLE)
            }
        is InvalidRangeException,
        is PastEndException,
        is EOFException -> ReadFailure(Problem.UNAVAILABLE)
        else -> null
    }

/**
 * Reads a remote file from one place on, over one request after the other when the server sends it
 * in parts. Opened once, read by one thread at a time; [close] comes from any thread, never waits
 * and ends what is under way.
 */
class RangeReader(
    private val http: Http,
    private val url: String,
    private val mediaHeaders: Map<String, String>,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val activeJob = AtomicReference<Job?>(null)
    private val reply = AtomicReference<Reply?>(null)
    private var pending: ByteArray? = null
    private var pendingOffset = 0
    private var position = 0L
    /** Of what was asked, and of the part that is coming. */
    private var askedLeft = UNKNOWN
    private var partLeft = UNKNOWN

    /** The size of the file, or [UNKNOWN]. */
    var size = UNKNOWN
        private set

    /** Whether another place costs nothing but a request. */
    var seekable = false
        private set

    @Volatile
    var responseHeaders: Map<String, String> = emptyMap()
        private set

    /** How much follows, or [UNKNOWN]. */
    fun open(from: Long, length: Long = UNKNOWN): Long {
        if (from < 0L) throw PastEndException()
        position = from
        askedLeft = length
        return if (length == 0L) 0L else openPart()
    }

    /** How many bytes, at least one, or -1 at the end. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (askedLeft == 0L || position == size) return -1
            if (closed.get()) throw InterruptedIOException("Closed")
            pending?.let {
                return copy(it, buffer, offset, length)
            }
            if (partLeft == 0L) {
                openPart()
                continue
            }
            val active = reply.get() ?: return -1
            val next = blocking { active.read() }
            when {
                next == null -> {
                    dropReply()
                    if (partLeft > 0L || size > position) throw EOFException("Cut short")
                    size = position
                }
                next.isNotEmpty() -> {
                    // Never more than announced: the next part would be out of place.
                    pending = if (partLeft in 0..<next.size) next.copyOf(partLeft.toInt()) else next
                    pendingOffset = 0
                }
            }
        }
    }

    override fun close() {
        closed.set(true)
        val running = activeJob.getAndSet(null)
        running?.cancel()
        dropReply(running)
    }

    private fun copy(chunk: ByteArray, buffer: ByteArray, offset: Int, length: Int): Int {
        val n = least(least(minOf(length, chunk.size - pendingOffset).toLong(), askedLeft), left())
        chunk.copyInto(buffer, offset, pendingOffset, pendingOffset + n.toInt())
        pendingOffset += n.toInt()
        if (pendingOffset == chunk.size) pending = null
        position += n
        if (askedLeft != UNKNOWN) askedLeft -= n
        if (partLeft != UNKNOWN) partLeft -= n
        return n.toInt()
    }

    private fun left() = if (size == UNKNOWN) UNKNOWN else size - position

    private fun openPart(): Long {
        val readBefore = partLeft == 0L
        dropReply()
        val opened = blocking {
            http
                .send(Request(url, headers = rangeHeaders(mediaHeaders, position, askedLeft)))
                .also {
                    // Cancellation can lose the result as runBlocking returns.
                    reply.set(it)
                    if (closed.get()) throw CancellationException("Closed")
                }
        }
        responseHeaders = opened.headers
        try {
            when (opened.status) {
                206 -> acceptPart(opened.headers)
                200 -> acceptWhole(opened)
                416 -> acceptEnd(opened.headers, readBefore)
                else -> throw HttpStatusIoException(opened.status)
            }
        } catch (e: IOException) {
            dropReply()
            throw e
        }
        return least(askedLeft, left())
    }

    private fun acceptPart(headers: Map<String, String>) {
        seekable = true
        val range = headers["content-range"]?.trim()
        val length = contentLength(headers)
        if (range == null) {
            if (position != 0L) throw InvalidRangeException("No range")
            partLeft = length
            return sized(length)
        }
        val (start, end, total) =
            RANGE.matchEntire(range)?.destructured ?: throw InvalidRangeException(range)
        val last = end.toLongOrNull() ?: throw InvalidRangeException(range)
        val whole = if (total == "*") UNKNOWN else total.toLongOrNull() ?: UNKNOWN
        partLeft = last - position + 1
        if (start.toLongOrNull() != position || partLeft <= 0L || whole in 0..last)
            throw InvalidRangeException(range)
        if (length != UNKNOWN && length != partLeft) throw InvalidRangeException("$range, $length")
        if (size in 0..last) throw InvalidRangeException("$range of $size")
        sized(whole)
    }

    private fun acceptWhole(reply: Reply) {
        seekable = reply.headers["accept-ranges"]?.trim().equals("bytes", ignoreCase = true)
        val length = contentLength(reply.headers)
        sized(length)
        if (length in 0..<position) throw PastEndException()
        partLeft = if (length == UNKNOWN) UNKNOWN else length - position
        if (position == length) return
        // It starts over.
        var extra = position
        while (extra > 0L) {
            val chunk = blocking { reply.read() } ?: throw PastEndException()
            if (chunk.size > extra) {
                pending = chunk
                pendingOffset = extra.toInt()
            }
            extra -= minOf(extra, chunk.size.toLong())
        }
    }

    private fun acceptEnd(headers: Map<String, String>, readBefore: Boolean) {
        val range = headers["content-range"]?.trim()
        val total = range?.let(PAST_END::matchEntire)?.groupValues?.get(1)?.toLongOrNull()
        // Without any size, it is the end when all before was read.
        if (total != position && (total != null || range != null || !readBefore))
            throw PastEndException()
        sized(position)
        dropReply()
    }

    /** What was announced once stays true. */
    private fun sized(total: Long) {
        if (total == UNKNOWN) return
        if (size != UNKNOWN && size != total) throw InvalidRangeException("$total, not $size")
        size = total
    }

    private fun <T> blocking(block: suspend () -> T): T {
        if (closed.get()) throw InterruptedIOException("Closed")
        return try {
            runBlocking {
                val job = coroutineContext.job
                activeJob.set(job)
                if (closed.get()) job.cancel()
                try {
                    block()
                } finally {
                    activeJob.compareAndSet(job, null)
                }
            }
        } catch (e: HttpFailed) {
            throw HttpFailedIoException(e)
        } catch (e: CancellationException) {
            dropReply()
            throw InterruptedIOException("Cancelled").apply { initCause(e) }
        } catch (e: InterruptedException) {
            dropReply()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted").apply { initCause(e) }
        }
    }

    /** Closing may take time, and the player would wait. A cancelled read ends first. */
    private fun dropReply(running: Job? = null) {
        val old = reply.getAndSet(null) ?: return
        CoroutineScope(Dispatchers.IO).launch {
            running?.join()
            try {
                old.close()
            } catch (_: Exception) {}
        }
    }

    companion object {
        const val UNKNOWN = -1L
    }
}

private fun least(a: Long, b: Long) =
    if (a == RangeReader.UNKNOWN) b else if (b == RangeReader.UNKNOWN) a else minOf(a, b)

private fun contentLength(headers: Map<String, String>) =
    headers["content-length"]?.trim()?.toLongOrNull()?.takeIf { it >= 0L } ?: RangeReader.UNKNOWN

/** Always a range, even from the start: it tells whether the server knows them. */
private fun rangeHeaders(media: Map<String, String>, from: Long, length: Long) = buildMap {
    putAll(media.filterKeys { !it.equals("range", true) && !it.equals("accept-encoding", true) })
    put("Range", "bytes=$from-${if (length > 0L) from + length - 1 else ""}")
    put("Accept-Encoding", "identity")
}
