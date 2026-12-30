package org.vehicoule.android

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException as Pe
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import java.io.EOFException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

/** Pure Kotlin range reader over [Http]; [close] cancels any active coroutine immediately. */
@OptIn(UnstableApi::class)
internal class HttpRangeReader(
    private val http: Http,
    private val url: String,
    private val mediaHeaders: Map<String, String>,
    private val assertNotMainThread: () -> Unit = {},
) {
    private val closed = AtomicBoolean(false)
    private val activeJob = AtomicReference<Job?>(null)
    private val reply = AtomicReference<Reply?>(null)
    private var pending: ByteArray? = null
    private var pendingOffset = 0
    private var currentPosition = 0L
    private var requestedRemaining = UNSET
    private var responseRemaining = UNSET
    private var resourceEnd = UNSET
    @Volatile
    var responseHeaders: Map<String, List<String>> = emptyMap()
        private set

    fun open(position: Long, length: Long): Long {
        assertNotMainThread()
        if (closed.get()) throw InterruptedIOException("Closed")
        if (position < 0L) throw DataSourceException(Pe.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        resourceEnd = UNSET
        currentPosition = position
        requestedRemaining = length
        return if (length == 0L) 0L else openSegment()
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        assertNotMainThread()
        if (length == 0) return 0
        if (requestedRemaining == 0L || currentPosition == resourceEnd) return C.RESULT_END_OF_INPUT
        if (closed.get()) throw InterruptedIOException("Closed")
        while (true) {
            val chunk = pending
            if (chunk != null) return copyPending(chunk, buffer, offset, length)
            val active = reply.get() ?: return C.RESULT_END_OF_INPUT
            val next = runCancellable { active.read() }
            if (next == null) {
                closeReply()
                if (responseRemaining > 0L) throw EOFException("Ended with $responseRemaining left")
                if (responseRemaining == 0L && openSegment() != 0L) continue
                if (resourceEnd > currentPosition) throw EOFException("Short response")
                requestedRemaining = 0L
                return C.RESULT_END_OF_INPUT
            }
            if (active.status == 206 && next.size > responseRemaining) {
                closeReply()
                throw InvalidRangeException("Body exceeds Content-Range")
            }
            if (next.isEmpty()) continue
            pending = next
            pendingOffset = 0
        }
    }

    fun close() {
        closed.set(true)
        activeJob.getAndSet(null)?.cancel()
        closeReply()
    }

    private fun copyPending(chunk: ByteArray, buffer: ByteArray, offset: Int, length: Int): Int {
        var n = minOf(length, chunk.size - pendingOffset)
        if (requestedRemaining != UNSET) n = minOf(n.toLong(), requestedRemaining).toInt()
        if (resourceEnd != UNSET) n = minOf(n.toLong(), resourceEnd - currentPosition).toInt()
        System.arraycopy(chunk, pendingOffset, buffer, offset, n)
        pendingOffset += n
        if (pendingOffset == chunk.size) pending = null
        currentPosition += n
        if (requestedRemaining != UNSET) requestedRemaining -= n
        if (responseRemaining != UNSET) responseRemaining -= n
        return n
    }

    private fun openSegment(): Long {
        val position = currentPosition
        closeReply()
        val opened = runCancellable {
            val headers = buildRangeHeaders(mediaHeaders, position, requestedRemaining)
            http.send(Request(url, headers = headers)).also {
                // Cancellation can discard the result as runBlocking returns.
                reply.set(it)
                if (closed.get()) {
                    closeReply()
                    throw InterruptedIOException("Closed")
                }
            }
        }
        responseHeaders = opened.headers.mapValues { listOf(it.value) }
        // Compare complete lengths before applying the caller's byte limit.
        val plan = planRangeResponse(opened.status, opened.headers, position, UNSET)
        if (plan !is RangePlan.Ok) closeReply()
        return when (plan) {
            is RangePlan.Ok -> {
                responseRemaining = plan.responseRemaining
                val remaining = plan.resourceRemaining
                if (remaining != UNSET && resourceEnd == UNSET) resourceEnd = position + remaining
                val available = if (resourceEnd == UNSET) UNSET else resourceEnd - position
                if (
                    (remaining != UNSET && remaining != available) ||
                        (available != UNSET && plan.responseRemaining > available)
                ) {
                    closeReply()
                    throw InvalidRangeException("Inconsistent resource length")
                }
                if (plan.skipBytes > 0L) skipFully(opened, plan.skipBytes)
                limited(requestedRemaining, available)
            }
            RangePlan.Empty ->
                if (resourceEnd > position) throw InvalidRangeException("Unexpected end") else 0L
            RangePlan.OutOfRange -> {
                // Without any size, it is the end when all before was read.
                val sized = opened.headers.keys.any { it.equals("content-range", true) }
                if (resourceEnd == UNSET && responseRemaining == 0L && !sized) 0L
                else throw DataSourceException(Pe.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            is RangePlan.InvalidRange -> throw InvalidRangeException(plan.detail)
            is RangePlan.HttpError -> throw HttpStatusIoException(plan.status, responseHeaders)
        }
    }

    private fun skipFully(active: Reply, bytesToSkip: Long) {
        var rem = bytesToSkip
        while (rem > 0L) {
            val chunk = runCancellable { active.read() }
            if (chunk == null) {
                closeReply()
                throw DataSourceException(Pe.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            if (chunk.size.toLong() <= rem) rem -= chunk.size.toLong()
            else {
                pending = chunk
                pendingOffset = rem.toInt()
                return
            }
        }
    }

    private fun <T> runCancellable(block: suspend () -> T): T {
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
            closeReply()
            throw InterruptedIOException("Cancelled").apply { initCause(e) }
        } catch (e: InterruptedException) {
            closeReply()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted").apply { initCause(e) }
        }
    }

    private fun closeReply() {
        try {
            reply.getAndSet(null)?.close()
        } catch (_: Exception) {}
    }
}
