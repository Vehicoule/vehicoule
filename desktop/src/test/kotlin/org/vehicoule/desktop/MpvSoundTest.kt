package org.vehicoule.desktop

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.SoundEvent

class MpvSoundTest {

    private fun withPlayer(
        windowSize: Int = MpvStreams.DEFAULT_WINDOW_SIZE,
        block: suspend (MpvSound, EventLog) -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sound = MpvSound(scope, audioOutput = "null", streamWindowSize = windowSize)
        val log = EventLog()
        val collector = launch(Dispatchers.Default) { sound.events.collect { log.add(it) } }
        try {
            block(sound, log)
        } finally {
            sound.close()
            collector.cancel()
            scope.cancel()
        }
    }

    private fun tempWav(durationMs: Int, freqHz: Double = 440.0): File {
        val file = Files.createTempFile("vehicoule-test-", ".wav").toFile()
        file.deleteOnExit()
        file.writeBytes(wavBytes(durationMs, freqHz))
        return file
    }

    private fun wavBytes(
        durationMs: Int,
        freqHz: Double = 440.0,
        sampleRate: Int = 22_050,
        channels: Int = 1,
    ): ByteArray {
        val bitsPerSample = 16
        val samples = (sampleRate * durationMs) / 1000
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

    @Test
    fun localLoadPauseResumeLengthPeriodicTicksAndSpeedBudget() = withPlayer { sound, log ->
        val wav = tempWav(2_000)

        // First load warms libmpv, then measure second local load against the 100 ms budget.
        sound.load(1L, Media(wav.absolutePath), startMs = 0L, play = true)
        val firstPlay = log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
        assertEquals(0L, firstPlay.seek)

        val length =
            log.all().filterIsInstance<SoundEvent.Length>().firstOrNull { it.load == 1L }
                ?: log.await<SoundEvent.Length> { it.load == 1L }
        assertTrue(length.durationMs in 1_800L..2_200L, "duration=${length.durationMs}")

        // Periodic 500 ms tick advances position while playing.
        val tick =
            log.await<SoundEvent.Moved>(timeoutMs = 2_000) {
                it.load == 1L && it.playing && it.positionMs >= 350L
            }
        assertTrue(tick.positionMs >= 350L)

        // Pause reports playing = false.
        sound.pause()
        val paused = log.await<SoundEvent.Moved> { it.load == 1L && !it.playing }
        assertFalse(paused.playing)

        // Resume reports playing = true again.
        sound.play()
        val resumed =
            log.await<SoundEvent.Moved> {
                it.load == 1L && it.playing && it.positionMs >= paused.positionMs
            }
        assertTrue(resumed.playing)

        // Warm local load to first Moved(playing = true) must stay under 100 ms.
        val startNs = System.nanoTime()
        sound.load(2L, Media(wav.absolutePath), startMs = 0L, play = true)
        log.await<SoundEvent.Moved> { it.load == 2L && it.playing }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue(elapsedMs < 100L, "warm local load took ${elapsedMs}ms (budget < 100ms)")
    }

    @Test
    fun seekReturnsSeekNumberAndReplacesWaitingSeek() = withPlayer { sound, log ->
        val wav = tempWav(5_000)
        sound.load(1L, Media(wav.absolutePath), startMs = 0L, play = true)
        log.await<SoundEvent.Moved> { it.load == 1L && it.playing }

        // Burst of seeks: one in flight, newer replaces the waiting one, last wins.
        sound.seek(1L, 1_000L)
        sound.seek(2L, 2_000L)
        sound.seek(3L, 3_000L)
        sound.seek(4L, 3_500L)

        val landed =
            log.await<SoundEvent.Moved> {
                it.load == 1L && it.seek == 4L && it.positionMs in 3_100L..4_200L
            }
        assertTrue(landed.playing)

        // Seek while paused also completes and reports playing = false.
        sound.pause()
        log.await<SoundEvent.Moved> { it.load == 1L && !it.playing }
        sound.seek(5L, 1_500L)
        val pausedSeek =
            log.await<SoundEvent.Moved> {
                it.load == 1L && it.seek == 5L && !it.playing && it.positionMs in 1_100L..2_000L
            }
        assertFalse(pausedSeek.playing)
    }

    @Test
    fun preparedEntryTakesOverGaplesslyAndNullForgetsIt() = withPlayer { sound, log ->
        val wavA = tempWav(800, 440.0)
        val wavB = tempWav(400, 660.0)

        sound.load(10L, Media(wavA.absolutePath), startMs = 0L, play = true)
        log.await<SoundEvent.Moved> { it.load == 10L && it.playing }
        sound.prepare(11L, Media(wavB.absolutePath))

        log.await<SoundEvent.Started> { it.load == 11L }
        log.await<SoundEvent.Moved> { it.load == 11L && it.playing }
        log.await<SoundEvent.Ended> { it.load == 11L }

        assertTrue(
            log.all().none { it is SoundEvent.Ended && it.load == 10L },
            "Ended must not fire when a prepared entry takes over",
        )

        // Prepare then forget with null: first track emits Ended.
        sound.load(20L, Media(wavA.absolutePath), startMs = 0L, play = true)
        log.await<SoundEvent.Moved> { it.load == 20L && it.playing }
        sound.prepare(21L, Media(wavB.absolutePath))
        sound.prepare(0L, null)

        val ended = log.await<SoundEvent.Ended> { it.load == 20L }
        assertEquals(0L, ended.seek)
        assertTrue(log.all().none { it is SoundEvent.Started && it.load == 21L })
    }

    @Test
    fun damagedMissingAndDisallowedAddressesFail() = withPlayer { sound, log ->
        val damaged = Files.createTempFile("vehicoule-damaged-", ".wav").toFile()
        damaged.deleteOnExit()
        damaged.writeBytes(ByteArray(256) { 0x5A })

        sound.load(1L, Media(damaged.absolutePath), startMs = 0L, play = true)
        val f1 = log.await<SoundEvent.Failed> { it.load == 1L }
        assertEquals(Problem.UNAVAILABLE, f1.problem)
        assertFalse(f1.expired)

        val missing = File(damaged.parentFile, "definitely-missing-${System.nanoTime()}.wav")
        sound.load(2L, Media(missing.absolutePath), startMs = 0L, play = true)
        val f2 = log.await<SoundEvent.Failed> { it.load == 2L }
        assertEquals(Problem.NOT_FOUND, f2.problem)
        assertFalse(f2.expired)

        // Raw HTTP URL without media.http must be refused.
        sound.load(3L, Media("https://example.invalid/direct.wav"), startMs = 0L, play = true)
        val f3 = log.await<SoundEvent.Failed> { it.load == 3L }
        assertEquals(Problem.UNAVAILABLE, f3.problem)
        assertFalse(f3.expired)

        // Non-path scheme must be refused.
        sound.load(4L, Media("edl://something"), startMs = 0L, play = true)
        val f4 = log.await<SoundEvent.Failed> { it.load == 4L }
        assertEquals(Problem.UNAVAILABLE, f4.problem)
    }

    @Test
    fun remotePlaybackExpiredAddressAndCutNetwork() =
        withPlayer(windowSize = 16 * 1024) { sound, log ->
            val bytes = wavBytes(1_200)
            val requests = CopyOnWriteArrayList<Request>()
            val http = RangeHttp(bytes, chunkSize = 8 * 1024, requests = requests)

            sound.load(
                1L,
                Media(
                    location = "https://example.invalid/stream.wav",
                    headers = mapOf("X-Token" to "ok"),
                    http = http,
                ),
                startMs = 0L,
                play = true,
            )
            log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
            assertTrue(requests.isNotEmpty())
            assertEquals("bytes=0-", requests[0].headers["Range"])
            assertEquals("identity", requests[0].headers["Accept-Encoding"])
            assertEquals("ok", requests[0].headers["X-Token"])
            log.await<SoundEvent.Ended> { it.load == 1L }

            // Expired address (403 -> expired = true).
            val expiredHttp = fakeHttp {
                object : Reply {
                    override val status = 403
                    override val headers = emptyMap<String, String>()

                    override suspend fun read(): ByteArray? = null

                    override fun close() = Unit
                }
            }
            sound.load(2L, Media("https://example.invalid/expired", http = expiredHttp), 0L, true)
            val fExpired = log.await<SoundEvent.Failed> { it.load == 2L }
            assertTrue(fExpired.expired)
            assertEquals(Problem.UNAVAILABLE, fExpired.problem)

            // Offline error -> OFFLINE.
            val offlineHttp = fakeHttp { throw HttpFailed(HttpFailed.Reason.OFFLINE) }
            sound.load(3L, Media("https://example.invalid/offline", http = offlineHttp), 0L, true)
            val fOffline = log.await<SoundEvent.Failed> { it.load == 3L }
            assertEquals(Problem.OFFLINE, fOffline.problem)
            assertFalse(fOffline.expired)

            // Network cut mid-stream -> Failed, not Ended.
            val cutHttp = fakeHttp {
                object : Reply {
                    override val status = 206
                    override val headers =
                        mapOf("content-range" to "bytes 0-${bytes.size - 1}/${bytes.size}")
                    private var sentHeader = false

                    override suspend fun read(): ByteArray? {
                        if (!sentHeader) {
                            sentHeader = true
                            return bytes.copyOfRange(0, 8 * 1024)
                        }
                        throw HttpFailed(HttpFailed.Reason.OFFLINE)
                    }

                    override fun close() = Unit
                }
            }
            sound.load(4L, Media("https://example.invalid/cut", http = cutHttp), 0L, true)
            val fCut = log.await<SoundEvent.Failed> { it.load == 4L }
            assertEquals(Problem.OFFLINE, fCut.problem)
            assertTrue(log.all().none { it is SoundEvent.Ended && it.load == 4L })
        }

    @Test
    fun stalledStreamEmitsStalledThenResumes() = withPlayer { sound, log ->
        // Stereo 44.1 kHz WAV: 176 KB/s so 80 KB (~450 ms) clears probesize and then drains cache.
        val bytes = wavBytes(2_000, sampleRate = 44_100, channels = 2)
        val gate = CompletableDeferred<Unit>()
        val http = fakeHttp {
            object : Reply {
                override val status = 206
                override val headers =
                    mapOf("content-range" to "bytes 0-${bytes.size - 1}/${bytes.size}")
                private var offset = 0

                override suspend fun read(): ByteArray? {
                    if (offset >= bytes.size) return null
                    if (offset == 0) {
                        val first = 80 * 1024
                        offset = first
                        return bytes.copyOfRange(0, first)
                    }
                    gate.await()
                    val end = minOf(offset + 32 * 1024, bytes.size)
                    val out = bytes.copyOfRange(offset, end)
                    offset = end
                    return out
                }

                override fun close() = Unit
            }
        }

        sound.load(1L, Media("https://example.invalid/slow.wav", http = http), 0L, true)
        log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
        log.await<SoundEvent.Stalled>(timeoutMs = 4_000) { it.load == 1L }

        gate.complete(Unit)
        val resumed = log.await<SoundEvent.Moved>(timeoutMs = 4_000) { it.load == 1L && it.playing }
        assertTrue(resumed.playing)
    }

    @Test
    fun newLoadAndCloseWhileReadingUnblockAtOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sound = MpvSound(scope, audioOutput = "null")
        val log = EventLog()
        val collector = launch(Dispatchers.Default) { sound.events.collect { log.add(it) } }
        val wav = wavBytes(2_000)
        val local = tempWav(800)

        fun hangingHttp(entered: CountDownLatch): Http = fakeHttp {
            val never = CompletableDeferred<ByteArray?>()
            object : Reply {
                override val status = 206
                override val headers =
                    mapOf("content-range" to "bytes 0-${wav.size - 1}/${wav.size}")
                private var first = true

                override suspend fun read(): ByteArray? {
                    if (first) {
                        first = false
                        return wav.copyOfRange(0, 4096)
                    }
                    entered.countDown()
                    return never.await()
                }

                override fun close() = Unit
            }
        }

        try {
            val entered1 = CountDownLatch(1)
            sound.load(
                1L,
                Media("https://example.invalid/hang1", http = hangingHttp(entered1)),
                0L,
                true,
            )
            assertTrue(entered1.await(4, TimeUnit.SECONDS), "mpv never entered first blocking read")

            // Loading something else unblocks the waiting read at once and plays the new track.
            val replaceStartNs = System.nanoTime()
            sound.load(2L, Media(local.absolutePath), 0L, true)
            log.await<SoundEvent.Moved> { it.load == 2L && it.playing }
            val replaceMs = (System.nanoTime() - replaceStartNs) / 1_000_000L
            assertTrue(replaceMs < 1_000L, "new load while reading took ${replaceMs}ms")

            val entered2 = CountDownLatch(1)
            sound.load(
                3L,
                Media("https://example.invalid/hang2", http = hangingHttp(entered2)),
                0L,
                true,
            )
            assertTrue(
                entered2.await(4, TimeUnit.SECONDS),
                "mpv never entered second blocking read",
            )

            val closeStartNs = System.nanoTime()
            sound.close()
            val closeMs = (System.nanoTime() - closeStartNs) / 1_000_000L
            assertTrue(closeMs < 1_500L, "close() while reading took ${closeMs}ms")
            assertEquals(0, sound.streamEntryCountForTest())
            assertEquals(0, sound.streamSessionCountForTest())
        } finally {
            sound.close()
            collector.cancel()
            scope.cancel()
        }
    }

    @Test
    fun twoHundredLoadsInARowStayCleanAndFast() = withPlayer { sound, log ->
        val wavA = tempWav(600, 440.0)
        val wavB = tempWav(600, 520.0)

        // Rapid burst of 180 loads coalesces cleanly, followed by 20 sequential loads that play.
        for (i in 1L..180L) {
            val file = if (i % 2L == 0L) wavA else wavB
            sound.load(i, Media(file.absolutePath), startMs = 0L, play = true)
        }
        log.await<SoundEvent.Moved> { it.load == 180L && it.playing }

        for (i in 181L..200L) {
            val file = if (i % 2L == 0L) wavA else wavB
            sound.load(i, Media(file.absolutePath), startMs = 0L, play = true)
            log.await<SoundEvent.Moved> { it.load == i && it.playing }
        }

        assertTrue(sound.entryCountForTest() <= 2, "entries leaked: ${sound.entryCountForTest()}")
        assertEquals(0, sound.streamEntryCountForTest())
        assertEquals(0, sound.streamSessionCountForTest())
    }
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
