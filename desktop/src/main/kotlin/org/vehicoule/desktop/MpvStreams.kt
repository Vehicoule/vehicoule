package org.vehicoule.desktop

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandles
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import org.vehicoule.engine.Media

/**
 * Feeds remote bytes to mpv through `mpv_stream_cb_add_ro`. Callbacks are static and live for the
 * lifetime of the process so GraalVM direct upcalls work and mpv can never call a freed stub.
 */
internal object MpvStreams {
    const val SCHEME = "vehicoule"
    const val DEFAULT_WINDOW_SIZE = 256 * 1024

    private val nextId = AtomicLong(1)
    private val entries = ConcurrentHashMap<String, StreamEntry>()
    private val sessions = ConcurrentHashMap<Long, StreamSession>()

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

    internal fun countsForTest(playerId: Long) =
        listOf(
            entries.values.count { it.playerId == playerId },
            sessions.values.count { it.entry.playerId == playerId },
        )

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
        entry.isOpen = true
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
}

internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Ignored during teardown or native callbacks.
    }
}
