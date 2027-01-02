package org.vehicoule.desktop

import java.io.EOFException
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.RangeReader
import org.vehicoule.engine.ReadFailure
import org.vehicoule.engine.readFailure

/** A remote file that mpv may open, by an address of our own. */
internal class StreamEntry(
    val id: String,
    val playerId: Long,
    val url: String,
    val headers: Map<String, String>,
    val http: Http,
    val windowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
) {
    val uri: String = "${MpvStreams.SCHEME}://$id"
    private val cancelled = AtomicBoolean(false)
    private val failure = AtomicReference<ReadFailure?>(null)
    private val session = AtomicReference<StreamSession?>(null)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun failure(): ReadFailure? = failure.get()

    fun recordFailure(why: ReadFailure) {
        if (!cancelled.get()) failure.compareAndSet(null, why)
    }

    fun attach(target: StreamSession) {
        // mpv asks again, at the change of song, for what it could not open early.
        failure.set(null)
        session.set(target)
        if (cancelled.get()) target.cancel()
    }

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) session.get()?.cancel()
    }
}

/** One reading of the stream by mpv: a small window of bytes, where it goes back and forth. */
internal class StreamSession(val entry: StreamEntry) : AutoCloseable {
    private val cancelled = AtomicBoolean(false)
    /** At the end of the window. */
    private val reader = AtomicReference<RangeReader?>(null)
    private val window by lazy { ByteArray(entry.windowSize) }
    private var windowStart = 0L
    private var windowEnd = 0L
    private var position = 0L
    private var totalSize = RangeReader.UNKNOWN
    private var seekable = false

    val isCancelled: Boolean
        get() = cancelled.get() || entry.isCancelled

    fun openInitial(): Boolean = attempt { openReader() }

    fun size(): Long = if (totalSize >= 0L) totalSize else Mpv.ERROR_UNSUPPORTED.toLong()

    fun seek(offset: Long): Long {
        if (isCancelled) return Mpv.ERROR_GENERIC.toLong()
        if (offset < 0L) return Mpv.ERROR_INVALID_PARAMETER.toLong()
        if (totalSize >= 0L && offset > totalSize) return Mpv.ERROR_GENERIC.toLong()
        // Without ranges, going on to a later place is faster than starting over.
        if (offset < windowStart || offset > windowEnd && seekable) {
            closeReader()
            windowStart = offset
            windowEnd = offset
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
            if (!attempt { fillWindow(wanted) }) return -1L
        }
        return -1L
    }

    fun cancel() {
        // mpv may keep the stream for long without reading it, and never closes it before.
        if (cancelled.compareAndSet(false, true)) closeReader()
    }

    override fun close() = cancel()

    private fun fillWindow(wanted: Long) {
        val source = reader.get() ?: openReader()
        val at = (windowEnd % window.size).toInt()
        // No more than asked, to keep what was read before.
        val room = if (position > windowEnd) position - windowEnd else wanted
        val read = source.read(window, at, minOf(room, window.size.toLong() - at).toInt())
        if (read < 0) sized(windowEnd) else windowEnd += read
        windowStart = maxOf(windowStart, windowEnd - window.size)
    }

    private fun openReader(): RangeReader {
        val opened = RangeReader(entry.http, entry.url, entry.headers)
        reader.set(opened)
        // Cancelled just before, nobody else would end it.
        if (isCancelled) closeReader()
        opened.open(windowEnd)
        if (opened.size != RangeReader.UNKNOWN) sized(opened.size)
        seekable = opened.seekable
        return opened
    }

    /** What was announced once stays true, over each new request. */
    private fun sized(total: Long) {
        if (totalSize >= 0L && totalSize != total) throw EOFException("$total, not $totalSize")
        totalSize = total
    }

    private fun closeReader() {
        reader.getAndSet(null)?.close()
    }

    /** After a failure, mpv may read again: from where it was, with a new request. */
    private fun attempt(block: () -> Unit): Boolean =
        try {
            block()
            // What just arrived would stay open.
            if (isCancelled) closeReader()
            !isCancelled
        } catch (e: Exception) {
            closeReader()
            if (!isCancelled)
                entry.recordFailure(readFailure(e) ?: ReadFailure(Problem.UNAVAILABLE))
            false
        }

    private fun copyFromWindow(buffer: MemorySegment, wanted: Long): Long {
        val available = minOf(wanted, windowEnd - position).toInt()
        val dst = buffer.reinterpret(available.toLong())
        val from = (position % window.size).toInt()
        val first = minOf(available, window.size - from)
        MemorySegment.copy(window, from, dst, JAVA_BYTE, 0L, first)
        MemorySegment.copy(window, 0, dst, JAVA_BYTE, first.toLong(), available - first)
        position += available
        return available.toLong()
    }
}
