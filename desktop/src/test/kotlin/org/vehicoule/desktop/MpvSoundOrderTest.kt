package org.vehicoule.desktop

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Problem
import org.vehicoule.engine.Media
import org.vehicoule.engine.SoundEvent

/** What the player counts on: which events come, and in which order. */
class MpvSoundOrderTest {
    private val url = "https://example.invalid/song.wav"

    private fun local(durationMs: Int) = Media(tempWav(durationMs).absolutePath)

    private fun damaged(): File =
        Files.createTempFile("vehicoule-damaged-", ".wav").toFile().apply {
            deleteOnExit()
            writeBytes(ByteArray(256) { 0x5A })
        }

    private fun EventLog.of(load: Long) = all().filter { it.load == load }

    @Test
    fun `a good answer that holds no sound fails`() = withPlayer { sound, log ->
        val http = RangeHttp(ByteArray(4096) { 0x5A })
        sound.load(1, Media(url, http = http), 0, play = true)
        val failed = log.await<SoundEvent.Failed> { it.load == 1L }
        assertEquals(SoundEvent.Failed(1, Problem.UNAVAILABLE, expired = false), failed)
    }

    @Test
    fun `stop, load and seek in a row keep the seek`() = withPlayer { sound, log ->
        val song = local(3_000)
        for (n in 1L..20L) {
            sound.stop()
            sound.load(n, song, 0, play = false)
            sound.seek(n, 2_000)
            val moved = log.await<SoundEvent.Moved> { it.load == n && it.seek == n }
            assertTrue(moved.positionMs in 1_900L..2_100L, "$moved")
        }
    }

    @Test
    fun `closing never leaves a thread behind, even interrupted`() = runBlocking {
        fun threads() =
            Thread.getAllStackTraces().keys.filterTo(HashSet()) { it.name.startsWith("mpv-") }
        val before = threads()
        val song = local(3_000)
        for (playing in listOf(false, true)) repeat(10) { ms ->
            val sound = MpvSound(CoroutineScope(Dispatchers.Default), audioOutput = "null")
            if (playing) {
                sound.load(1, song, 0, play = true)
                withTimeout(5_000) { sound.events.first { it is SoundEvent.Moved } }
            }
            // Also while mpv is still being created.
            Thread.sleep(ms.toLong())
            Thread.currentThread().interrupt()
            sound.close()
            assertTrue(Thread.interrupted(), "the interruption was swallowed")
        }
        withTimeout(5_000) { while ((threads() - before).isNotEmpty()) delay(10) }
    }

    @Test
    fun `an event follows a seek on a server without ranges`() =
        withPlayer(8 * 1024) { sound, log ->
            val bytes = wavBytes(4_000)
            val http = fakeHttp {
                val pieces =
                    bytes.asIterable().chunked(8 * 1024) { it.toByteArray() }.toMutableList()
                reply(200, mapOf("content-length" to "${bytes.size}")) {
                    pieces.removeFirstOrNull()
                }
            }
            sound.load(1, Media(url, http = http), 0, play = false)
            log.await<SoundEvent.Moved> { it.load == 1L }
            for ((seek, position) in listOf(1L to 3_800L, 2L to 500L)) {
                sound.seek(seek, position)
                val moved = log.await<SoundEvent.Moved> { it.seek == seek }
                assertTrue(moved.positionMs in position - 5..position + 5, "$moved")
            }
        }

    @Test
    fun `an event follows a seek asked while the track ends`() = withPlayer { sound, log ->
        val song = local(200)
        for (n in 1L..8L) {
            sound.load(n, song, 0, play = true)
            log.await<SoundEvent.Moved> { it.load == n && it.playing }
            delay(120 + n * 15)
            val seen = log.all().size
            if (log.of(n).any { it is SoundEvent.Ended }) continue
            sound.seek(n, 190)
            sound.seek(n + 100, 195)
            withTimeout(5_000) {
                while (
                    log.all().drop(seen).none {
                        it is SoundEvent.Ended || it is SoundEvent.Moved && it.seek == n + 100
                    }
                ) delay(5)
            }
        }
    }

    @Test
    fun `a late reader misses nothing`() = runBlocking {
        MpvSound(CoroutineScope(Dispatchers.Default), audioOutput = "null").use { sound ->
            sound.load(1, Media("/nowhere/song.wav"), 0, play = true)
            delay(500)
            // The events wait for their reader; mpv may be slow to start on a busy computer.
            assertEquals(1, withTimeout(10_000) { sound.events.first() }.load)
        }
    }

    @Test
    fun `a prepared file that is missing fails, then the track ends`() = withPlayer { sound, log ->
        sound.load(10, local(600), 0, play = true)
        sound.prepare(11, Media("/nowhere/song.wav"))
        val failed = log.await<SoundEvent.Failed> { true }
        assertEquals(SoundEvent.Failed(11, Problem.NOT_FOUND, expired = false), failed)
        log.await<SoundEvent.Ended> { it.load == 10L }
    }

    @Test
    fun `a prepared one that cannot be opened fails, then the track ends`() =
        withPlayer { sound, log ->
            val expired = Media(url, http = fakeHttp { reply(403) })
            val cases = listOf(Media(damaged().path) to false, expired to true)
            for ((i, case) in cases.withIndex()) {
                val load = 10L * (i + 1)
                sound.load(load, local(500), 0, play = true)
                sound.prepare(load + 1, case.first)
                val failed = log.await<SoundEvent.Failed> { true }
                assertEquals(
                    SoundEvent.Failed(load + 1, Problem.UNAVAILABLE, expired = case.second),
                    failed,
                )
                assertEquals(0, log.await<SoundEvent.Ended> { it.load == load }.seek)
                assertEquals(1, log.of(load + 1).size, "${log.all()}")
                assertTrue(log.of(load).last() is SoundEvent.Ended)
            }
        }

    /** Plays once the next one is prepared: a busy computer could need more than these 400 ms. */
    private fun MpvSound.playThenFollow(next: Media) {
        load(1, local(400), 0, play = false)
        prepare(2, next)
        play()
    }

    @Test
    fun `the last audible position precedes the stall while the next song opens`() =
        withPlayer { sound, log ->
            val gate = CompletableDeferred<Unit>()
            val slow = fakeHttp {
                gate.await()
                RangeHttp(wavBytes(700)).send(it)
            }
            sound.playThenFollow(Media(url, http = slow))
            log.await<SoundEvent.Stalled> { it.load == 1L }
            assertEquals(SoundEvent.Moved(1, 0, 400, true), log.of(1).dropLast(1).last())
            assertEquals(emptyList(), log.of(2))
            gate.complete(Unit)
            log.await<SoundEvent.Started> { it.load == 2L }
            assertTrue(log.of(1).none { it is SoundEvent.Ended })
        }

    private fun slow(durationMs: Int) =
        Media(
            url,
            http =
                fakeHttp { request ->
                    delay(400)
                    RangeHttp(wavBytes(durationMs)).send(request)
                },
        )

    @Test
    fun `an online song follows another without a gap, even from a slow server`() =
        noGapAfter(slow(2_000))

    @Test fun `nor after a file on the disk`() = noGapAfter(local(2_000))

    private fun noGapAfter(first: Media) = withPlayer { sound, log ->
        sound.load(1, first, 0, play = true)
        sound.prepare(2, slow(700))
        log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
        val start = TimeSource.Monotonic.markNow()
        log.await<SoundEvent.Moved> { it.load == 2L && it.playing }
        val gap = start.elapsedNow() - 2_000.milliseconds
        assertTrue(gap < 250.milliseconds, "a gap of $gap")
        assertTrue(log.of(1).none { it is SoundEvent.Stalled })
        log.await<SoundEvent.Ended> { it.load == 2L }
    }

    @Test
    fun `next plays at once what is prepared, even from a slow server`() =
        withPlayer { sound, log ->
            sound.load(1, slow(30_000), 0, play = true)
            sound.prepare(2, slow(700))
            log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
            // Once the first is read to its end, mpv opens the second.
            withTimeout(5_000) { while (sound.countsForTest().last() < 2) delay(10) }
            delay(1_000)
            val start = TimeSource.Monotonic.markNow()
            sound.skip(2)
            log.await<SoundEvent.Moved> { it.load == 2L && it.playing }
            assertTrue(start.elapsedNow() < 250.milliseconds, "after ${start.elapsedNow()}")
            log.await<SoundEvent.Ended> { it.load == 2L }
            assertTrue(log.all().none { it is SoundEvent.Started || it is SoundEvent.Failed })
            assertTrue(log.of(1).none { it is SoundEvent.Ended })
        }

    @Test
    fun `next wakes a paused player, whenever the track ends by itself`() =
        withPlayer { sound, log ->
            val long = local(5_000)
            for (n in 1L..16L) {
                val next = 2 * n + 1
                sound.load(2 * n, local(300), 0, play = true)
                sound.prepare(next, long)
                log.await<SoundEvent.Moved> { it.load == 2 * n && it.playing }
                delay(n * 20)
                if (n % 3 == 0L) sound.pause()
                sound.skip(next)
                withTimeout(2_000) {
                    while ((log.of(next).lastOrNull() as? SoundEvent.Moved)?.playing != true) delay(
                        5,
                    )
                }
            }
            assertTrue(log.all().none { it is SoundEvent.Failed })
        }

    @Test
    fun `next to one that is not there fails`() = withPlayer { sound, log ->
        sound.load(1, local(3_000), 0, play = true)
        log.await<SoundEvent.Moved> { it.playing }
        sound.skip(2)
        log.await<SoundEvent.Failed> { it.load == 2L }
        withTimeout(1_000) { while (sound.countsForTest() != listOf(0, 0, 0)) delay(10) }
    }

    @Test
    fun `a next song that is replaced is let go, and the new one is opened ahead`() =
        withPlayer { sound, log ->
            val opened = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            sound.load(1, local(3_000), 0, play = true)
            sound.prepare(2, unfinished(opened) { closed.complete(Unit) })
            withTimeout(2_000) { opened.await() }
            val asked = CompletableDeferred<Unit>()
            sound.prepare(3, unfinished(asked))
            withTimeout(1_000) {
                closed.await()
                asked.await()
            }
            assertTrue(log.of(1).none { it is SoundEvent.Ended })

            val last = CompletableDeferred<Unit>()
            sound.prepare(4, unfinished(last))
            withTimeout(1_000) { last.await() }
            sound.stop()
            withTimeout(1_000) { while (sound.countsForTest() != listOf(0, 0, 0)) delay(10) }
        }

    /** Longer than what mpv reads ahead: its connection then waits, and nobody reads it. */
    private suspend fun MpvSound.prepareLongSong(onClose: () -> Unit) {
        val sent = AtomicInteger()
        val size = 64 shl 20
        val http = fakeHttp {
            val start = wavBytes(60_000)
            // The sizes that a WAV announces at its start.
            ByteBuffer.wrap(start).order(LITTLE_ENDIAN).putInt(4, size - 8).putInt(40, size - 44)
            reply(200, mapOf("content-length" to "$size"), onClose) {
                sent.incrementAndGet()
                start
            }
        }
        prepare(2, Media(url, http = http))
        withTimeout(10_000) {
            var before = -1
            while (before < 2 || before != sent.get()) {
                before = sent.get()
                delay(300)
            }
        }
    }

    @Test
    fun `it is let go too when the song playing went back and is far from its end`() =
        withPlayer { sound, log ->
            val closed = CompletableDeferred<Unit>()
            // More than what mpv reads ahead, so its end is not known any more once back at the
            // start.
            sound.load(1, local(600_000), 590_000, play = true)
            sound.prepareLongSong { closed.complete(Unit) }
            sound.seek(5, 0)
            log.await<SoundEvent.Moved> { it.seek == 5L && it.playing }
            sound.prepare(3, null)
            withTimeout(2_000) { closed.await() }
        }

    @Test
    fun `a connection slow to close does not hold the player`() = withPlayer { sound, log ->
        val closing = CompletableDeferred<Unit>()
        sound.load(1, local(30_000), 0, play = true)
        sound.prepareLongSong {
            closing.complete(Unit)
            Thread.sleep(1_000)
        }
        log.await<SoundEvent.Moved> { it.load == 1L && it.playing }
        // Another next song: mpv lets the first one go at once.
        sound.prepare(3, local(400))
        withTimeout(2_000) { closing.await() }
        val start = TimeSource.Monotonic.markNow()
        sound.pause()
        log.await<SoundEvent.Moved> { !it.playing }
        assertTrue(start.elapsedNow() < 400.milliseconds, "paused after ${start.elapsedNow()}")
    }

    /** All but its last byte comes, so its connection stays open. */
    private fun unfinished(asked: CompletableDeferred<Unit>, onClose: () -> Unit = {}): Media {
        val bytes = wavBytes(700)
        val http = fakeHttp {
            asked.complete(Unit)
            var sent = false
            reply(200, mapOf("content-length" to "${bytes.size + 1}"), onClose) {
                if (sent) awaitCancellation() else bytes.also { sent = true }
            }
        }
        return Media(url, http = http)
    }

    @Test
    fun `a server that answers at once but sends its first bytes late is told as a stall`() =
        withPlayer { sound, log ->
            val gate = CompletableDeferred<Unit>()
            val bytes = wavBytes(700)
            val late = fakeHttp {
                var sent = false
                reply(200, mapOf("content-length" to "${bytes.size}")) {
                    gate.await()
                    bytes.takeIf { !sent.also { sent = true } }
                }
            }
            sound.load(1, local(1_500), 0, play = true)
            sound.prepare(2, Media(url, http = late))
            log.await<SoundEvent.Stalled> { it.load == 1L }
            assertEquals(SoundEvent.Moved(1, 0, 1_500, true), log.of(1).dropLast(1).last())
            gate.complete(Unit)
            log.await<SoundEvent.Started> { it.load == 2L }
        }

    @Test
    fun `a file on the disk follows without a stall`() = withPlayer { sound, log ->
        sound.playThenFollow(local(700))
        log.await<SoundEvent.Started> { it.load == 2L }
        assertTrue(log.of(1).none { it is SoundEvent.Stalled })
    }

    @Test
    fun `a prepared one starts once it is open, before any other event`() =
        withPlayer { sound, log ->
            val asked = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val song = RangeHttp(wavBytes(700))
            val slow = fakeHttp {
                asked.complete(Unit)
                gate.await()
                song.send(it)
            }
            sound.playThenFollow(Media(url, http = slow))
            withTimeout(5_000) { asked.await() }
            delay(200)
            assertEquals(emptyList(), log.of(2))
            gate.complete(Unit)
            log.await<SoundEvent.Ended> { it.load == 2L }
            assertEquals(SoundEvent.Started(2), log.of(2).first())
            assertTrue(log.of(2).any { it is SoundEvent.Moved && it.playing })
            assertTrue(log.of(1).none { it is SoundEvent.Ended })
        }

    @Test
    fun `a prepared one still being opened gives way to a seek, or when it is not wanted`() {
        val orders =
            listOf<Pair<Long, (MpvSound) -> Unit>>(
                0L to { it.seek(7, 100) },
                0L to { it.prepare(3, null) },
                0L to { it.prepare(3, local(400)) },
            )
        for ((seek, order) in orders) withPlayer { sound, log ->
            val asked = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val song = RangeHttp(wavBytes(700))
            val slow = fakeHttp {
                asked.complete(Unit)
                gate.await()
                song.send(it)
            }
            sound.playThenFollow(Media(url, http = slow))
            withTimeout(5_000) { asked.await() }
            delay(200)
            assertTrue(log.of(1).none { it is SoundEvent.Ended })
            order(sound)
            // An older number than the seek: the player opens the track again at that place.
            assertEquals(seek, log.await<SoundEvent.Ended> { it.load == 1L }.seek)
            gate.complete(Unit)
            delay(300)
            assertEquals(emptyList(), log.all().filter { it.load != 1L })
            // And the player still works.
            sound.load(4, local(300), 0, play = true)
            log.await<SoundEvent.Ended> { it.load == 4L }
        }
    }

    @Test
    fun `a seek to the end does not go through the start`() = withPlayer { sound, log ->
        val song = local(1_000)
        for (n in 1L..10L) {
            sound.load(n, song, 0, play = true)
            log.await<SoundEvent.Moved> { it.load == n && it.playing }
            sound.seek(n, 1_000)
            log.await<SoundEvent.Ended> { it.load == n }
            val after = log.of(n).filterIsInstance<SoundEvent.Moved>().filter { it.seek == n }
            assertTrue(after.all { it.positionMs > 900 }, "$after")
        }
    }

    @Test
    fun `nothing sounds behind a track that fails`() = withPlayer { sound, log ->
        val bytes = wavBytes(2_000)
        val cut = fakeHttp {
            var first = true
            reply(206, mapOf("content-range" to "bytes 0-${bytes.size - 1}/${bytes.size}")) {
                if (first) bytes.copyOf(20_000).also { first = false } else null
            }
        }
        for (n in 1L..5L) {
            sound.load(n * 10, Media(url, http = cut), 0, play = true)
            sound.prepare(n * 10 + 1, local(400))
            log.await<SoundEvent.Failed> { it.load == n * 10 }
            delay(100)
            assertEquals(emptyList(), log.of(n * 10 + 1))
        }
    }

    @Test
    fun `a load does not wake the paused track before it`() = withPlayer { sound, log ->
        val song = local(3_000)
        for (n in 1L..20L) {
            sound.load(n, song, 0, play = true)
            log.await<SoundEvent.Moved> { it.load == n && it.playing }
            sound.pause()
            log.await<SoundEvent.Moved> { it.load == n && !it.playing }
            // Longer than the time between two positions.
            if (n % 5 == 0L) delay(550)
        }
        for (n in 1L..20L) {
            val moves = log.of(n).filterIsInstance<SoundEvent.Moved>()
            assertFalse(moves.last().playing, "$moves")
        }
    }

    @Test
    fun `a server that sends short parts plays to the end`() = withPlayer { sound, log ->
        val bytes = wavBytes(500)
        val http = fakeHttp { request ->
            val from = request.headers.getValue("Range").filter(Char::isDigit).toInt()
            val part = bytes.copyOfRange(from, minOf(from + 5_000, bytes.size))
            var sent = false
            val range = "bytes $from-${from + part.size - 1}/${bytes.size}"
            reply(206, mapOf("content-range" to range)) {
                part.takeIf { !sent.also { sent = true } }
            }
        }
        sound.load(1, Media(url, http = http), 0, play = true)
        val length = log.await<SoundEvent.Length> { it.load == 1L }
        assertEquals(500, length.durationMs)
        log.await<SoundEvent.Ended> { it.load == 1L }
        val last = log.of(1).filterIsInstance<SoundEvent.Moved>().last()
        assertTrue(log.of(1).none { it is SoundEvent.Failed }, "$last")
    }
}
