package org.vehicoule.desktop

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.engine.Http
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.SoundEvent

internal fun withPlayer(
    windowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
    block: suspend (MpvSound, EventLog) -> Unit,
) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val sound = MpvSound(scope, audioOutput = "null", streamWindowSize = windowSize)
    val log = EventLog()
    val collector = launch(Dispatchers.Default) { sound.events.collect { log.add(it) } }
    try {
        block(sound, log)
    } catch (e: Throwable) {
        throw AssertionError("${e.message}, after ${log.all()}", e)
    } finally {
        sound.close()
        collector.cancel()
        scope.cancel()
    }
}

internal fun tempWav(durationMs: Int, freqHz: Double = 440.0): File {
    val file = Files.createTempFile("vehicoule-test-", ".wav").toFile()
    file.deleteOnExit()
    file.writeBytes(wavBytes(durationMs, freqHz))
    return file
}

internal fun wavBytes(
    durationMs: Int,
    freqHz: Double = 440.0,
    sampleRate: Int = 22_050,
    channels: Int = 1,
): ByteArray {
    val bitsPerSample = 16
    val samples = (sampleRate.toLong() * durationMs / 1000).toInt()
    val dataSize = samples * channels * (bitsPerSample / 8)
    val out = ByteArrayOutputStream(44 + dataSize)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray(Charsets.US_ASCII))
    header.putInt(36 + dataSize)
    header.put("WAVE".toByteArray(Charsets.US_ASCII))
    header.put("fmt ".toByteArray(Charsets.US_ASCII))
    header.putInt(16)
    header.putShort(1)
    header.putShort(channels.toShort())
    header.putInt(sampleRate)
    header.putInt(sampleRate * channels * (bitsPerSample / 8))
    header.putShort((channels * (bitsPerSample / 8)).toShort())
    header.putShort(bitsPerSample.toShort())
    header.put("data".toByteArray(Charsets.US_ASCII))
    header.putInt(dataSize)
    out.write(header.array())

    val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until samples) {
        val v = (sin(2.0 * PI * freqHz * i / sampleRate) * 8000.0).toInt().toShort()
        repeat(channels) { pcm.putShort(v) }
    }
    out.write(pcm.array())
    return out.toByteArray()
}

internal class EventLog {
    private val items = CopyOnWriteArrayList<SoundEvent>()
    private var cursor = 0

    fun add(event: SoundEvent) {
        items.add(event)
    }

    fun all(): List<SoundEvent> = items.toList()

    suspend inline fun <reified T : SoundEvent> await(
        timeoutMs: Long = 5_000L,
        crossinline match: (T) -> Boolean,
    ): T =
        try {
            withTimeout(timeoutMs) {
                while (true) {
                    while (cursor < items.size) {
                        val ev = items[cursor++]
                        if (ev is T && match(ev)) return@withTimeout ev
                    }
                    delay(5)
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
        } catch (t: Throwable) {
            throw AssertionError(
                "Timed out waiting for ${T::class.simpleName}; seen=${items.toList()}",
                t,
            )
        }
}

internal fun reply(
    status: Int,
    headers: Map<String, String> = emptyMap(),
    onClose: () -> Unit = {},
    next: suspend () -> ByteArray? = { null },
): Reply =
    object : Reply {
        override val status = status
        override val headers = headers

        override suspend fun read() = next()

        override fun close() = onClose()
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
