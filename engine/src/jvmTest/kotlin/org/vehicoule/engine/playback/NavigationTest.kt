package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `next advances across repeat modes and wraps only on repeat ALL`() = runTest {
        val sound = FakeSound(autoStart = true)
        val (a, b) = listOf(track("a"), track("b"))
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a, b))
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }

        player.repeat(Repeat.ONE)
        player.state.first { it.repeat == Repeat.ONE }
        player.next()
        player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }

        val loadsAtEnd = sound.loads.size
        player.next()
        runCurrent()
        assertEquals(b.id, player.state.value.current?.item?.id)
        assertEquals(loadsAtEnd, sound.loads.size)

        player.repeat(Repeat.OFF)
        player.next()
        runCurrent()
        assertEquals(b.id, player.state.value.current?.item?.id)
        assertEquals(loadsAtEnd, sound.loads.size)

        player.repeat(Repeat.ALL)
        player.state.first { it.repeat == Repeat.ALL }
        player.next()
        player.state.first { it.current?.item?.id == a.id && it.status == Status.PLAYING }
    }

    @Test
    fun `track end repeats on ONE, wraps on ALL, and ends on OFF with resume from first`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val (a, b) = listOf(track("a"), track("b"))
            val player = harness.run { player(sound = sound) }

            player.play(listOf(a, b))
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }
            player.repeat(Repeat.ONE)
            player.state.first { it.repeat == Repeat.ONE }

            val loadA = sound.loads.last().load
            sound.emit(SoundEvent.Moved(loadA, 0, 10_000, true))
            player.state.first { it.clock.positionMs == 10_000L }
            val callsBeforeRepeat = sound.calls.value.size
            sound.emit(SoundEvent.Ended(loadA, 0))
            sound.calls.first { it.size > callsBeforeRepeat }
            player.state.first {
                it.status == Status.PLAYING &&
                    it.current?.item?.id == a.id &&
                    it.clock.positionMs == 0L
            }

            player.repeat(Repeat.ALL)
            player.jump(player.queue.value.entries[1].id)
            player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }
            sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
            player.state.first { it.current?.item?.id == a.id && it.status == Status.PLAYING }

            player.repeat(Repeat.OFF)
            player.jump(player.queue.value.entries[1].id)
            player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }
            sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
            player.state.first { it.status == Status.ENDED }

            player.resume()
            player.state.first {
                it.status == Status.PLAYING &&
                    it.current?.item?.id == a.id &&
                    it.clock.positionMs == 0L
            }
            assertEquals(0, player.queue.value.current)
        }

    @Test
    fun `previous restarts after 3 s or on first entry unless repeat ALL`() = runTest {
        val sound = FakeSound(autoStart = true)
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))
        val player = harness.run { player(sound = sound) }

        player.play(listOf(a, b, c), startAt = 1)
        player.state.first { it.status == Status.PLAYING && it.current?.item?.id == b.id }

        // Pause at exact 3001 ms so Clock.now() is deterministic regardless of wall clock.
        player.pause()
        player.state.first { it.status == Status.PAUSED }
        player.seek(3_001)
        player.state.first { it.clock.positionMs == 3_001L }
        player.previous()
        player.state.first { it.current?.item?.id == b.id && it.clock.positionMs == 0L }

        // Exactly 3000 ms is not "more than 3 s", so it moves to the previous entry.
        player.seek(3_000)
        player.state.first { it.clock.positionMs == 3_000L }
        player.previous()
        player.state.first { it.current?.item?.id == a.id }

        // On first entry with repeat OFF: restarts at 0.
        player.pause()
        player.state.first { it.status == Status.PAUSED }
        player.seek(500)
        player.state.first { it.clock.positionMs == 500L }
        player.previous()
        player.state.first { it.current?.item?.id == a.id && it.clock.positionMs == 0L }

        // On first entry with repeat ALL and <= 3 s: wraps to last entry.
        player.repeat(Repeat.ALL)
        player.state.first { it.repeat == Repeat.ALL }
        player.seek(500)
        player.state.first { it.clock.positionMs == 500L }
        player.previous()
        player.state.first { it.current?.item?.id == c.id }

        // On first entry with repeat ALL and > 3 s: restarts current entry.
        player.jump(player.queue.value.entries[0].id)
        player.state.first { it.current?.item?.id == a.id && it.status == Status.PLAYING }
        player.pause()
        player.state.first { it.status == Status.PAUSED }
        player.seek(5_000)
        player.state.first { it.clock.positionMs == 5_000L }
        player.previous()
        player.state.first { it.current?.item?.id == a.id && it.clock.positionMs == 0L }
    }

    @Test
    fun `queue updates before state so both never contradict each other`() = runTest {
        val player = harness.run { player() }
        val (a, b, c) = listOf(track("a"), track("b"), track("c"))
        val contradictions = mutableListOf<String>()

        val watcher =
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                player.state.collect { s ->
                    val q = player.queue.value
                    val expected =
                        if (q.current == -1) {
                            if (q.entries.isNotEmpty()) {
                                contradictions += "current=-1 with non-empty queue"
                            }
                            null
                        } else {
                            q.entries.getOrNull(q.current)
                        }
                    if (expected != s.current) {
                        contradictions += "queue[$q] disagreed with state.current=${s.current}"
                    }
                }
            }

        player.play(listOf(a, b, c))
        player.state.first { it.status == Status.PLAYING }
        player.next()
        player.state.first { it.current?.item?.id == b.id }
        player.shuffle(true)
        player.state.first { it.shuffled }
        player.remove(player.state.value.current!!.id)
        player.queue.first { it.entries.size == 2 }
        player.remove(player.queue.value.entries[0].id)
        player.queue.first { it.entries.size == 1 }
        player.remove(player.queue.value.entries[0].id)
        player.state.first { it.status == Status.STOPPED }
        watcher.cancel()

        assertEquals(emptyList(), contradictions)
    }
}
