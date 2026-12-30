package org.vehicoule.desktop

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_DOUBLE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import org.vehicoule.api.Problem
import org.vehicoule.engine.Media

/** The libmpv functions we call. The library is never unloaded: mpv does not support it. */
internal object Mpv {
    const val FORMAT_FLAG = 3
    const val FORMAT_INT64 = 4
    const val FORMAT_DOUBLE = 5
    const val FORMAT_NODE_MAP = 8

    const val ERROR_INVALID_PARAMETER = -4
    const val ERROR_OPTION_NOT_FOUND = -5
    const val ERROR_LOADING_FAILED = -13
    const val ERROR_UNSUPPORTED = -18
    const val ERROR_GENERIC = -20

    const val EVENT_NONE = 0
    const val EVENT_SHUTDOWN = 1
    const val EVENT_START_FILE = 6
    const val EVENT_END_FILE = 7
    const val EVENT_FILE_LOADED = 8
    const val EVENT_SEEK = 20
    const val EVENT_PLAYBACK_RESTART = 21
    const val EVENT_PROPERTY_CHANGE = 22

    const val END_EOF = 0
    const val END_ERROR = 4
    const val END_REDIRECT = 5
    val ENDED_BY_ITSELF = listOf(END_EOF, END_ERROR, END_REDIRECT)

    const val PROP_PAUSE = 1L
    const val PROP_PAUSED_FOR_CACHE = 2L
    const val PROP_DURATION = 3L
    const val WAIT_FOREVER = -1.0

    val REMOTE_OPTIONS =
        listOf(
            "access-references=no",
            "demuxer=lavf",
            "cache=yes",
            "demuxer-lavf-probesize=65536",
            "demuxer-lavf-analyzeduration=0.5",
        )

    private val BASE_OPTIONS =
        listOf(
            "vid" to "no",
            "vo" to "null",
            "audio-display" to "no",
            "config" to "no",
            "terminal" to "no",
            "idle" to "yes",
            "keep-open" to "no",
            "gapless-audio" to "yes",
            "access-references" to "no",
            "load-unsafe-playlists" to "no",
            "autoload-files" to "no",
            "sub-auto" to "no",
            "audio-file-auto" to "no",
            "cover-art-auto" to "no",
            "cache-pause-initial" to "no",
            "audio-buffer" to "0.05",
            // Its own default keeps up to 200 MB of a song in memory.
            "demuxer-max-bytes" to "16MiB",
            "demuxer-max-back-bytes" to "4MiB",
            "stream-lavf-o" to "protocol_whitelist=${MpvStreams.SCHEME}",
            "demuxer-lavf-o" to "protocol_whitelist=${MpvStreams.SCHEME}",
        )
    private val OPTIONAL_OFF = listOf("load-scripts", "ytdl", "load-auto-profiles")

    val linker: Linker = Linker.nativeLinker()
    private val createLock = Any()

    private val library: SymbolLookup by lazy {
        SymbolLookup.libraryLookup(resolveLibraryPath(), Arena.global())
    }

    private fun resolveLibraryPath(): Path {
        val bundled =
            ProcessHandle.current()
                .info()
                .command()
                .map { Path.of(it).parent?.parent?.resolve("Frameworks/libmpv.2.dylib") }
                .orElse(null)
        if (bundled != null && Files.isRegularFile(bundled)) return bundled
        val dir =
            System.getenv("LIBMPV_LGPL_DIR")?.takeIf { it.isNotBlank() }
                ?: error("LIBMPV_LGPL_DIR is not set, run inside `nix develop`")
        return Path.of(dir, "libmpv.2.dylib")
    }

    private fun function(name: String, type: FunctionDescriptor): MethodHandle =
        linker.downcallHandle(library.find(name).orElseThrow(), type)

    private val setLocale by lazy {
        linker.downcallHandle(
            linker.defaultLookup().find("setlocale").orElseThrow(),
            FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS),
        )
    }
    private val create by lazy { function("mpv_create", FunctionDescriptor.of(ADDRESS)) }
    private val initialize by lazy {
        function("mpv_initialize", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    }
    private val setOption by lazy {
        function(
            "mpv_set_option_string",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
        )
    }
    private val command by lazy {
        function("mpv_command", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
    }
    private val commandRet by lazy {
        function("mpv_command_ret", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS))
    }
    private val freeNodeContents by lazy {
        function("mpv_free_node_contents", FunctionDescriptor.ofVoid(ADDRESS))
    }
    private val getProperty by lazy {
        function(
            "mpv_get_property",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
        )
    }
    private val setProperty by lazy {
        function(
            "mpv_set_property",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS),
        )
    }
    private val observeProperty by lazy {
        function(
            "mpv_observe_property",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_INT),
        )
    }
    private val waitEvent by lazy {
        function("mpv_wait_event", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_DOUBLE))
    }
    private val wakeup by lazy { function("mpv_wakeup", FunctionDescriptor.ofVoid(ADDRESS)) }
    private val terminate by lazy {
        function("mpv_terminate_destroy", FunctionDescriptor.ofVoid(ADDRESS))
    }
    private val addProtocol by lazy {
        function(
            "mpv_stream_cb_add_ro",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
        )
    }

    fun check(code: Int, what: String) = check(code >= 0) { "mpv: $what failed ($code)" }

    fun openPlayer(playerId: Long, audioOutput: String?): MemorySegment {
        var handle = MemorySegment.NULL
        try {
            handle = create()
            for ((name, value) in BASE_OPTIONS) option(handle, name, value)
            if (!audioOutput.isNullOrBlank()) option(handle, "ao", audioOutput)
            for (name in OPTIONAL_OFF) option(handle, name, "no", optional = true)
            initialize(handle)
            registerStreams(handle, playerId)
            observe(handle, PROP_PAUSE, "pause", FORMAT_FLAG)
            observe(handle, PROP_PAUSED_FOR_CACHE, "paused-for-cache", FORMAT_FLAG)
            observe(handle, PROP_DURATION, "duration", FORMAT_DOUBLE)
            return handle
        } catch (t: Throwable) {
            if (handle != MemorySegment.NULL) quietly { terminate(handle) }
            throw t
        }
    }

    /** Run after the last command. The event thread still reads mpv, and mpv calls the streams. */
    fun closePlayer(handle: MemorySegment, eventThread: Thread?, playerId: Long) {
        if (handle != MemorySegment.NULL) {
            quietly { wakeup(handle) }
            eventThread?.join()
            quietly { terminate(handle) }
        }
        MpvStreams.removePlayer(playerId)
    }

    fun create(): MemorySegment =
        synchronized(createLock) {
            Arena.ofConfined().use { arena ->
                // mpv refuses to start unless numbers use a dot. 4 is LC_NUMERIC on macOS.
                val ignored = setLocale.invokeExact(4, arena.allocateFrom("C")) as MemorySegment
                val handle = create.invokeExact() as MemorySegment
                check(handle != MemorySegment.NULL) { "mpv_create returned nothing" }
                handle
            }
        }

    fun initialize(mpv: MemorySegment) = check(initialize.invokeExact(mpv) as Int, "initialize")

    /**
     * [optional] options may be missing from our LGPL build, which is as safe as turning them off.
     */
    fun option(mpv: MemorySegment, name: String, value: String, optional: Boolean = false) =
        Arena.ofConfined().use { arena ->
            val code =
                setOption.invokeExact(mpv, arena.allocateFrom(name), arena.allocateFrom(value))
                    as Int
            if (!(optional && code == ERROR_OPTION_NOT_FOUND)) check(code, "option $name")
        }

    private fun argv(arena: Arena, args: Array<out String>): MemorySegment {
        val array = arena.allocate(ADDRESS, args.size + 1L)
        args.forEachIndexed { i, arg ->
            array.setAtIndex(ADDRESS, i.toLong(), arena.allocateFrom(arg))
        }
        array.setAtIndex(ADDRESS, args.size.toLong(), MemorySegment.NULL)
        return array
    }

    fun command(mpv: MemorySegment, vararg args: String): Int =
        Arena.ofConfined().use { arena ->
            command.invokeExact(mpv, argv(arena, args)) as Int
        }

    /** Runs a command and extracts `playlist_entry_id` from its result map when present. */
    fun commandWithEntryId(mpv: MemorySegment, vararg args: String): Pair<Int, Long?> =
        Arena.ofConfined().use { arena ->
            val node = arena.allocate(16, 8)
            val code = commandRet.invokeExact(mpv, argv(arena, args), node) as Int
            if (code < 0) return code to null
            try {
                if (node.get(JAVA_INT, 8) != FORMAT_NODE_MAP) return code to null
                val listPtr = node.get(ADDRESS, 0)
                if (listPtr == MemorySegment.NULL) return code to null
                val list = listPtr.reinterpret(24)
                val count = list.get(JAVA_INT, 0)
                if (count <= 0) return code to null
                val valuesPtr = list.get(ADDRESS, 8)
                val keysPtr = list.get(ADDRESS, 16)
                if (valuesPtr == MemorySegment.NULL || keysPtr == MemorySegment.NULL) {
                    return code to null
                }
                val values = valuesPtr.reinterpret(16L * count)
                val keys = keysPtr.reinterpret(8L * count)
                for (i in 0 until count) {
                    val key = readCString(keys.getAtIndex(ADDRESS, i.toLong()), 256)
                    val value = values.asSlice(16L * i, 16)
                    if (key == "playlist_entry_id" && value.get(JAVA_INT, 8) == FORMAT_INT64) {
                        return code to value.get(JAVA_LONG, 0)
                    }
                }
                code to null
            } finally {
                freeNodeContents.invokeExact(node)
            }
        }

    fun observe(mpv: MemorySegment, id: Long, name: String, format: Int) =
        Arena.ofConfined().use { arena ->
            val code = observeProperty.invokeExact(mpv, id, arena.allocateFrom(name), format) as Int
            check(code, "observe $name")
        }

    fun double(mpv: MemorySegment, name: String): Double? =
        Arena.ofConfined().use { arena ->
            val out = arena.allocate(JAVA_DOUBLE)
            val code =
                getProperty.invokeExact(mpv, arena.allocateFrom(name), FORMAT_DOUBLE, out) as Int
            if (code < 0) null else out.get(JAVA_DOUBLE, 0)
        }

    fun flag(mpv: MemorySegment, name: String): Boolean? =
        Arena.ofConfined().use { arena ->
            val out = arena.allocate(JAVA_INT)
            val code =
                getProperty.invokeExact(mpv, arena.allocateFrom(name), FORMAT_FLAG, out) as Int
            if (code < 0) null else out.get(JAVA_INT, 0) != 0
        }

    fun setFlag(mpv: MemorySegment, name: String, value: Boolean): Int =
        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(JAVA_INT)
            buf.set(JAVA_INT, 0, if (value) 1 else 0)
            setProperty.invokeExact(mpv, arena.allocateFrom(name), FORMAT_FLAG, buf) as Int
        }

    sealed interface Event {
        data object None : Event

        data object Shutdown : Event

        data class StartFile(val entryId: Long) : Event

        data object FileLoaded : Event

        data object Seek : Event

        data object PlaybackRestart : Event

        data class EndFile(val entryId: Long, val reason: Int, val error: Int) : Event

        data class PropertyFlag(val id: Long, val value: Boolean?) : Event

        data class PropertyDouble(val id: Long, val value: Double?) : Event
    }

    fun nextEvent(mpv: MemorySegment, timeoutSec: Double): Event {
        val ptr = waitEvent.invokeExact(mpv, timeoutSec) as MemorySegment
        if (ptr == MemorySegment.NULL) return Event.None
        val event = ptr.reinterpret(24)
        val id = event.get(JAVA_INT, 0)
        val userdata = event.get(JAVA_LONG, 8)
        val data = event.get(ADDRESS, 16)
        return when (id) {
            EVENT_NONE -> Event.None
            EVENT_SHUTDOWN -> Event.Shutdown
            EVENT_START_FILE -> {
                val entryId =
                    if (data != MemorySegment.NULL) data.reinterpret(8).get(JAVA_LONG, 0) else -1L
                Event.StartFile(entryId)
            }
            EVENT_FILE_LOADED -> Event.FileLoaded
            EVENT_SEEK -> Event.Seek
            EVENT_PLAYBACK_RESTART -> Event.PlaybackRestart
            EVENT_END_FILE -> {
                if (data == MemorySegment.NULL) Event.EndFile(-1L, END_ERROR, ERROR_GENERIC)
                else {
                    val end = data.reinterpret(32)
                    Event.EndFile(
                        entryId = end.get(JAVA_LONG, 8),
                        reason = end.get(JAVA_INT, 0),
                        error = end.get(JAVA_INT, 4),
                    )
                }
            }
            EVENT_PROPERTY_CHANGE -> parseProperty(userdata, data)
            else -> Event.None
        }
    }

    private fun parseProperty(id: Long, data: MemorySegment): Event {
        if (data == MemorySegment.NULL) return Event.None
        val prop = data.reinterpret(24)
        val format = prop.get(JAVA_INT, 8)
        val valuePtr = prop.get(ADDRESS, 16)
        return when (format) {
            FORMAT_FLAG ->
                Event.PropertyFlag(
                    id,
                    if (valuePtr != MemorySegment.NULL)
                        valuePtr.reinterpret(4).get(JAVA_INT, 0) != 0
                    else null,
                )
            FORMAT_DOUBLE ->
                Event.PropertyDouble(
                    id,
                    if (valuePtr != MemorySegment.NULL) valuePtr.reinterpret(8).get(JAVA_DOUBLE, 0)
                    else null,
                )
            else -> Event.None
        }
    }

    fun wakeup(mpv: MemorySegment) {
        wakeup.invokeExact(mpv)
    }

    fun terminate(mpv: MemorySegment) {
        terminate.invokeExact(mpv)
    }

    /** [player] comes back in every open call, so each stream belongs to one player. */
    fun registerStreams(mpv: MemorySegment, player: Long) =
        Arena.ofConfined().use { arena ->
            val code =
                addProtocol.invokeExact(
                    mpv,
                    arena.allocateFrom(MpvStreams.SCHEME),
                    MemorySegment.ofAddress(player),
                    MpvStreams.open,
                ) as Int
            check(code, "stream_cb_add_ro")
        }

    fun loadfile(
        mpv: MemorySegment,
        uri: String,
        mode: String,
        remote: Boolean,
        startMs: Long = 0L,
    ): Long? {
        val opts = buildList {
            if (remote) addAll(REMOTE_OPTIONS)
            if (startMs > 0L) add("start=${seconds(startMs)}")
        }
        val (code, id) =
            if (opts.isEmpty()) commandWithEntryId(mpv, "loadfile", uri, mode)
            else commandWithEntryId(mpv, "loadfile", uri, mode, "-1", opts.joinToString(","))
        return if (code < 0) null else id
    }

    fun seekAbsolute(mpv: MemorySegment, positionMs: Long): Int =
        command(mpv, "seek", seconds(positionMs), "absolute")

    fun seconds(ms: Long): String = String.format(Locale.US, "%.3f", ms / 1000.0)

    fun timePosMs(mpv: MemorySegment): Long? =
        double(mpv, "time-pos")
            ?.takeIf { it.isFinite() }
            ?.let { (it * 1000.0).toLong().coerceAtLeast(0L) }

    fun setPaused(mpv: MemorySegment, paused: Boolean) {
        if (mpv == MemorySegment.NULL) return
        setFlag(mpv, "pause", paused)
        wakeup(mpv)
    }

    fun stop(mpv: MemorySegment) {
        if (mpv == MemorySegment.NULL) return
        command(mpv, "stop")
        wakeup(mpv)
    }

    fun rejectMedia(media: Media): Problem? {
        val loc = media.location
        if (media.http != null) {
            val ok = loc.startsWith("http://", true) || loc.startsWith("https://", true)
            return if (ok) null else Problem.UNAVAILABLE
        }
        if (!loc.startsWith("/") || '\u0000' in loc) return Problem.UNAVAILABLE
        return if (File(loc).isFile) null else Problem.NOT_FOUND
    }

    fun readCString(ptr: MemorySegment, maxBytes: Long): String {
        val bounded = ptr.reinterpret(maxBytes)
        var len = 0L
        while (len < maxBytes && bounded.get(JAVA_BYTE, len) != 0.toByte()) len++
        if (len == 0L) return ""
        val bytes = ByteArray(len.toInt())
        MemorySegment.copy(bounded, JAVA_BYTE, 0L, bytes, 0, len.toInt())
        return String(bytes, Charsets.UTF_8)
    }
}
