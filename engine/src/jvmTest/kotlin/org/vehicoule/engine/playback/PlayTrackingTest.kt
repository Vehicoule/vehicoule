package org.vehicoule.engine.playback

import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Kind
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.clearPlays

@OptIn(ExperimentalCoroutinesApi::class)
class PlayTrackingTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `play counts at 30 s heard, updates on leave, and uses Tables recordPlay`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val (a, b) = listOf(track("a", durationMs = 180_000), track("b", durationMs = 180_000))
        player.restored()

        player.play(listOf(a, b))
        val loadA = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(loadA, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }

        // 28 s heard: not recorded yet.
        for (i in 1..14) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(loadA, 0, i * 2_000L, true))
            runCurrent()
        }
        player.flush()
        assertEquals(0, harness.database.use { playQueries.plays().executeAsList().size })

        // 30 s heard: recorded once.
        advanceTimeBy(2_000)
        sound.emit(SoundEvent.Moved(loadA, 0, 30_000, true))
        runCurrent()
        player.flush()
        val at30 = harness.database.use { playQueries.plays().executeAsList() }
        assertEquals(1, at30.size)
        assertEquals(a.id.value, at30.single().item_id)
        assertTrue(at30.single().played_ms >= 30_000L)

        // Hear 16 s more then leave track: same row updated with final played time.
        for (i in 1..8) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(loadA, 0, 30_000L + i * 2_000L, true))
            runCurrent()
        }
        player.next()
        val loadB = sound.awaitLoads(2).last().load
        player.flush()
        val afterLeave = harness.database.use { playQueries.plays().executeAsList() }
        assertEquals(1, afterLeave.size)
        assertEquals(at30.single().started_at_ms, afterLeave.single().started_at_ms)
        assertTrue(afterLeave.single().played_ms >= 46_000L)

        // History cleared while B is playing: B started before clearPlays, so it stays out.
        sound.emit(SoundEvent.Moved(loadB, 0, 0, true))
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == b.id }
        for (i in 1..10) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(loadB, 0, i * 2_000L, true))
            runCurrent()
        }
        harness.database.use { clearPlays(Universe.MUSIC) }
        for (i in 11..18) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(loadB, 0, i * 2_000L, true))
            runCurrent()
        }
        player.stop()
        player.flush()
        assertEquals(emptyList(), harness.database.use { playQueries.plays().executeAsList() })
    }

    @Test
    fun `short track counts at natural end while skipped track before 30 s does not`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val shortTrack = track("short", durationMs = 12_000)
        val skipped = track("skipped", durationMs = 180_000)
        player.restored()

        player.play(listOf(skipped, shortTrack))
        val load1 = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load1, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }
        for (i in 1..5) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load1, 0, i * 2_000L, true))
            runCurrent()
        }
        player.next()
        val load2 = sound.awaitLoads(2).last().load
        sound.emit(SoundEvent.Moved(load2, 0, 0, true))
        player.state.first { it.current?.item?.id == shortTrack.id && it.status == Status.PLAYING }

        for (i in 1..6) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load2, 0, i * 2_000L, true))
            runCurrent()
        }
        sound.emit(SoundEvent.Ended(load2, 0))
        player.state.first { it.status == Status.ENDED }
        player.flush()

        val plays = harness.database.use { playQueries.plays().executeAsList() }
        assertEquals(listOf(shortTrack.id.value), plays.map { it.item_id })
    }

    @Test
    fun `heard time ignores seeks and large forward jumps`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val a = track("a", durationMs = 180_000)
        player.restored()

        player.play(listOf(a))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }

        for (i in 1..5) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load, 0, i * 2_000L, true))
            runCurrent()
        }
        player.seek(100_000)
        val seek1 = sound.awaitSeeks(1).last().seek
        sound.emit(SoundEvent.Moved(load, seek1, 100_000, true))
        runCurrent()

        // Unsolicited jump of 20 s (> 2.5 s step): must not count.
        sound.emit(SoundEvent.Moved(load, seek1, 120_000, true))
        runCurrent()

        for (i in 1..5) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load, seek1, 120_000L + i * 2_000L, true))
            runCurrent()
        }
        player.stop()
        player.flush()

        assertEquals(emptyList(), harness.database.use { playQueries.plays().executeAsList() })
    }

    @Test
    fun `repeat ONE records a new play on each repetition`() = runTest {
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        val a = track("a", durationMs = 40_000)
        player.restored()

        player.repeat(Repeat.ONE)
        player.play(listOf(a))
        val load1 = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load1, 0, 0, true))
        player.state.first { it.status == Status.PLAYING }

        for (i in 1..16) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(load1, 0, i * 2_000L, true))
            runCurrent()
        }
        sound.emit(SoundEvent.Ended(load1, 0))
        sound.awaitLoads(2)

        val activeLoad = sound.loads.last().load
        val activeSeek = sound.seeks.lastOrNull()?.seek ?: 0L
        sound.emit(SoundEvent.Moved(activeLoad, activeSeek, 0, true))
        runCurrent()
        for (i in 1..16) {
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(activeLoad, activeSeek, i * 2_000L, true))
            runCurrent()
        }
        player.stop()
        player.flush()

        val plays = harness.database.use { playQueries.plays().executeAsList() }
        assertEquals(2, plays.size)
        assertTrue(plays[0].started_at_ms != plays[1].started_at_ms)
    }

    @Test
    fun `film, episode, chapter and book write progress and finish at 95 percent while tracks never do`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }
            player.restored()

            // Tracks never write progress even when played past 95%.
            val song = track("song", durationMs = 40_000)
            player.play(listOf(song))
            val loadSong = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(loadSong, 0, 0, true))
            player.state.first { it.status == Status.PLAYING }
            for (i in 1..19) {
                advanceTimeBy(2_000)
                sound.emit(SoundEvent.Moved(loadSong, 0, i * 2_000L, true))
                runCurrent()
            }
            player.pause()
            player.flush()
            assertEquals(1, harness.database.use { playQueries.plays().executeAsList().size })
            assertEquals(emptyList(), harness.readProgress())

            var expectedLoads = 1
            for (kind in listOf(Kind.FILM, Kind.EPISODE, Kind.CHAPTER, Kind.BOOK)) {
                val item = mediaItem("item-${kind.name.lowercase()}", kind, durationMs = 100_000)
                player.play(listOf(item))
                expectedLoads++
                val load = sound.awaitLoads(expectedLoads).last().load
                sound.emit(SoundEvent.Moved(load, 0, 40_000, true))
                player.state.first {
                    it.current?.item?.id == item.id && it.clock.positionMs == 40_000L
                }
                player.pause()
                player.flush()

                val mid = harness.readProgress().first { it.itemId == item.id.value }
                assertEquals(40_000L, mid.positionMs)
                assertTrue(abs(mid.fraction - 0.4) < 0.01, "expected ~0.4, got ${mid.fraction}")
                assertNull(harness.readMarks().find { it.itemId == item.id.value }?.finishedAtMs)

                player.resume()
                sound.emit(SoundEvent.Moved(load, 0, 95_000, true))
                player.state.first { it.clock.positionMs == 95_000L }
                player.pause()
                player.flush()

                assertNotNull(
                    harness.readMarks().find { it.itemId == item.id.value }?.finishedAtMs,
                    "expected $kind to be marked finished at 95%",
                )
                val done = harness.readProgress().first { it.itemId == item.id.value }
                assertEquals(0L, done.positionMs)
                assertEquals(0.0, done.fraction)
            }
        }
}
