package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Problem
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.engine.Connection
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

/** Only what the network stopped plays again by itself, and only for 10 minutes. */
@OptIn(ExperimentalCoroutinesApi::class)
class NetworkCutTest {
    private val harness = PlaybackHarness()
    private val network = FakeNetwork()
    private val sound = FakeSound(autoStart = true)

    /** The phone may say that it is connected before anything can be reached. */
    private var reachable = true
    private var slow: CompletableDeferred<Unit>? = null
    private val opener = FakeOpener { id, _ ->
        val wasReachable = reachable
        slow?.await()
        if (wasReachable) Answer.Ok(Playable(Media("https://any.example/${id.value}")))
        else Answer.Failed(Problem.OFFLINE)
    }
    private lateinit var player: QueuePlayer

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private suspend fun TestScope.playing() {
        if (!::player.isInitialized) {
            player = harness.run {
                player(sound = sound, opener = opener, connection = network.connection)
            }
            // That comes from another thread, in real time.
            player.restored()
        }
        player.play(listOf(track("a"), track("b")))
        player.state.first { it.status == Status.PLAYING }
    }

    private fun lose() {
        network.connection.value = Connection.NONE
        reachable = false
        sound.emit(SoundEvent.Failed(sound.loads.last().load, Problem.OFFLINE, expired = false))
    }

    private fun back(on: Connection = Connection.METERED) {
        reachable = true
        network.connection.value = on
    }

    private suspend fun TestScope.cut() {
        playing()
        lose()
        player.state.first { it.status == Status.PAUSED && it.problem == Problem.OFFLINE }
    }

    private fun TestScope.wait(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    private fun assertSilent(loads: Int = 1) {
        assertEquals(Status.PAUSED, player.state.value.status)
        assertEquals(loads, sound.loads.size)
    }

    @Test
    fun `another app that plays when the network is back is left alone`() = runTest {
        cut()
        sound.isTaken = true
        back()
        wait(1.minutes)
        assertSilent()
    }

    @Test
    fun `the network back after 9 minutes plays again at the same place`() = runTest {
        playing()
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 42_000, true))
        player.state.first { it.clock.positionMs == 42_000L }
        lose()
        wait(9.minutes)
        assertSilent()
        back()
        wait(5.seconds)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals("a", player.state.value.current?.item?.id?.value)
        assertEquals(42_000L, sound.loads.last().startMs)
    }

    @Test
    fun `the network back after 11 minutes plays nothing`() = runTest {
        cut()
        wait(11.minutes)
        back()
        wait(1.minutes)
        assertSilent()
    }

    @Test
    fun `any command in between leaves the music silent`() = runTest {
        val commands =
            listOf<QueuePlayer.() -> Unit>(
                { pause() },
                { seek(10_000) },
                { stop() },
                { addLast(listOf(track("c"))) },
                { remove(queue.value.entries.last().id) },
                { shuffle(true) },
            )
        for ((i, command) in commands.withIndex()) {
            cut()
            player.command()
            wait(1.minutes)
            back()
            wait(1.minutes)
            assertTrue(player.state.value.status != Status.PLAYING, "command $i")
        }
    }

    @Test
    fun `a sleep timer that ends in between leaves the music silent`() = runTest {
        playing()
        player.sleep(Sleep.After(5.minutes))
        lose()
        wait(6.minutes)
        back()
        wait(1.minutes)
        assertSilent()
    }

    @Test
    fun `music that something else had paused before stays paused`() = runTest {
        playing()
        // A call.
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 1_000, false))
        player.state.first { it.status == Status.PAUSED }
        lose()
        wait(1.minutes)
        back()
        wait(1.minutes)
        assertSilent()
    }

    @Test
    fun `a call that refuses the sound when the network is back is the last word`() = runTest {
        cut()
        sound.autoStart = false
        back()
        wait(5.seconds)
        sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 0, false))
        wait(1.seconds)
        assertSilent(loads = 2)
        network.connection.value = Connection.FREE
        wait(1.minutes)
        assertSilent(loads = 2)
        assertEquals(0, sound.calls.value.count { it == SoundCall.Play })
    }

    @Test
    fun `an answer asked for before the network was back is asked again, once`() = runTest {
        playing()
        lose()
        player.state.first { it.problem == Problem.OFFLINE }
        slow = CompletableDeferred()
        player.resume()
        player.state.first { it.status == Status.LOADING }
        network.connection.value = Connection.FREE
        wait(1.minutes)
        assertEquals(1, sound.loads.size)
        val late = slow
        slow = null
        reachable = true
        late?.complete(Unit)
        wait(1.seconds)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals(2, sound.loads.size)
    }

    @Test
    fun `songs of the radio that come during the cut do not end the wait`() = runTest {
        val page = CompletableDeferred<Answer<ItemList>>()
        player = harness.run {
            player(
                sound = sound,
                opener = opener,
                radio = FakeRadio { _, _ -> page.await() },
                connection = network.connection,
            )
        }
        player.restored()
        player.playRadio(track("a"))
        player.state.first { it.status == Status.PLAYING }
        lose()
        player.state.first { it.problem == Problem.OFFLINE }
        page.complete(Answer.Ok(ItemList(listOf(track("b")))))
        wait(1.minutes)
        assertSilent()
        back()
        wait(5.seconds)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertEquals("a", player.state.value.current?.item?.id?.value)
    }

    @Test
    fun `a flapping network does not loop`() = runTest {
        cut()
        val before = opener.calls.value.size
        // Never there long enough to be used.
        repeat(100) {
            network.connection.value = Connection.FREE
            wait(1.seconds)
            network.connection.value = Connection.NONE
            wait(1.seconds)
        }
        assertEquals(before, opener.calls.value.size)

        // There, but nothing answers: once each time, and never on its own.
        repeat(3) {
            network.connection.value = Connection.FREE
            wait(30.seconds)
            network.connection.value = Connection.NONE
            wait(30.seconds)
        }
        assertEquals(before + 3, opener.calls.value.size)

        // Trying does not start the 10 minutes again.
        wait(5.minutes)
        back()
        wait(1.minutes)
        assertSilent()
    }
}
