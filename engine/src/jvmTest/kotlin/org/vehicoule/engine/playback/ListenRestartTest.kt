package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.clearPlays

@OptIn(ExperimentalCoroutinesApi::class)
class ListenRestartTest {
    private val harness = PlaybackHarness()

    @AfterTest fun clean() = runBlocking { harness.close() }

    private suspend fun plays() =
        harness.database.use { playQueries.plays().executeAsList().map { it.played_ms } }

    private fun TestScope.listen(sound: FakeSound, load: Long, from: Long, to: Long) {
        for (at in from..to step 500) {
            sound.emit(SoundEvent.Moved(load, 0, at, true))
            runCurrent()
            advanceTimeBy(500)
        }
    }

    @Test
    fun `a track longer than its tags resumes at its place`() = runTest {
        val scope = harness.childScope(backgroundScope.coroutineContext)
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, scope = scope) }
        player.play(listOf(track("a", durationMs = 60_000)))
        val a = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Length(a, 90_000))
        sound.emit(SoundEvent.Moved(a, 0, 65_000, true))
        player.state.first { it.status == Status.PLAYING }
        player.pause()
        sound.emit(SoundEvent.Moved(a, 0, 65_000, false))
        runCurrent()
        player.flush()
        assertEquals(65_000, harness.readSession()?.positionMs)
        scope.cancel()
        scope.coroutineContext.job.join()

        val again = harness.run { player(sound = FakeSound()) }
        again.restored()
        assertEquals(65_000, again.state.value.clock.positionMs)
        assertEquals(90_000, again.state.value.durationMs)
        again.resume()
        runCurrent()
        assertEquals(90_000, again.state.value.durationMs)
    }

    private suspend fun TestScope.interrupt(first: Long, length: Long = 90_000) {
        val scope = harness.childScope(backgroundScope.coroutineContext)
        val sound = FakeSound()
        val player = harness.run { player(sound = sound, scope = scope) }
        player.play(listOf(track("a", durationMs = 90_000)))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Length(load, length))
        listen(sound, load, 0, first)
        player.pause()
        runCurrent()
        player.flush()
        scope.cancel()
        scope.coroutineContext.job.join()
    }

    private suspend fun TestScope.acrossRestart(
        first: Long,
        second: Long,
        clear: Boolean = false,
    ): List<Long> {
        interrupt(first)
        if (clear) harness.database.use { clearPlays(Universe.MUSIC) }
        advanceTimeBy(60_000)
        val sound2 = FakeSound()
        val again = harness.run { player(sound = sound2) }
        again.restored()
        again.resume()
        val load = sound2.awaitLoads(1).single()
        listen(sound2, load.load, load.startMs, load.startMs + second)
        again.stop()
        again.flush()
        return plays()
    }

    @Test
    fun `one listen over a restart counts once`() = runTest {
        assertEquals(listOf(70_000L), acrossRestart(35_000, 35_000))
    }

    @Test
    fun `20 s before and 20 s after a restart count`() = runTest {
        assertEquals(listOf(40_000L), acrossRestart(20_000, 20_000))
    }

    @Test
    fun `plays count after the history was cleared with a clock one day ahead`() = runTest {
        // What an older version of the app wrote.
        harness.database.use {
            settingQueries.setSetting("history_cleared_at", "${harness.baseNowMs + 86_400_000}")
        }
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.play(listOf(track("a")))
        listen(sound, sound.awaitLoads(1).single().load, 0, 35_000)
        player.stop()
        player.flush()
        assertEquals(1, plays().size)
    }

    @Test
    fun `a listen from before the history was cleared stays out after a restart`() = runTest {
        assertEquals(emptyList(), acrossRestart(35_000, 35_000, clear = true))
    }

    @Test
    fun `a restart near the measured end starts a fresh listen at zero`() = runTest {
        interrupt(20_000, length = 22_000)
        val sound = FakeSound()
        val player = harness.run { player(sound = sound) }
        player.resume()
        val load = sound.awaitLoads(1).single()
        assertEquals(0L, load.startMs)
        listen(sound, load.load, 0, 15_000)
        player.stop()
        player.flush()
        assertEquals(emptyList(), plays())
    }
}
