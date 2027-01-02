package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.Talk

/** What is not the song is jumped over, unless the user goes there. A song lasts 40 s here. */
@OptIn(ExperimentalCoroutinesApi::class)
class TalkTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    private class Heard(val item: String, val fromMs: Long, var toMs: Long) {
        override fun toString() = "$item ${(fromMs + 250) / 500 / 2.0}-${(toMs + 250) / 500 / 2.0}"
    }

    private class Room(
        private val test: TestScope,
        harness: PlaybackHarness,
        talk: Map<String, List<Talk>>,
        mpv: Boolean,
    ) {
        private val sound = LifelikeSound(test.backgroundScope, { test.currentTime }, mpv)
        private val opener = FakeOpener { id, _ ->
            Answer.Ok(Playable(Media(id.value), talk = talk[id.value].orEmpty()))
        }
        val opened
            get() = opener.calls.value.map { it.item.value }

        val player = harness.run { test.player(sound, opener) }

        /** Once the last session is back: that comes from another thread, in real time. */
        suspend fun play(vararg items: Item) {
            player.restored()
            player.play(items.toList())
        }

        /** What sounds during [ms], each stretch without a jump, to the half second. */
        fun listen(ms: Long): String {
            val heard = mutableListOf<Heard>()
            val until = test.currentTime + ms
            while (test.currentTime < until) {
                test.advanceTimeBy(20)
                test.runCurrent()
                if (!sound.audible) continue
                val (item, at) = sound.current!!.item to sound.positionMs
                val last = heard.lastOrNull()
                if (last?.item == item && at in last.toMs..last.toMs + 20) last.toMs = at
                else heard += Heard(item, at, at)
            }
            return heard.filter { it.toMs > it.fromMs }.joinToString()
        }
    }

    private val everywhere = listOf(Talk(37_000, 40_000), Talk(15_000, 18_000), Talk(0, 3_000))

    private fun playing(
        vararg talk: Pair<String, List<Talk>>,
        block: suspend Room.() -> Unit,
    ) {
        for (mpv in listOf(false, true)) runTest {
            val room = Room(this, harness, talk.toMap(), mpv)
            val items = talk.map { track(it.first, durationMs = LifelikeSound.LENGTH) }
            room.play(*items.toTypedArray())
            room.block()
        }
    }

    @Test
    fun `talk at the start, in the middle and at the end is not heard`() =
        playing("a" to everywhere, "b" to emptyList()) {
            assertEquals("a 3.0-15.0, a 18.0-37.0, b 0.0-9.0", listen(40_000))
        }

    @Test
    fun `a next song that starts with talk starts after it`() =
        playing("a" to emptyList(), "b" to everywhere) {
            assertEquals("a 0.0-40.0, b 3.0-13.0", listen(50_000))
        }

    @Test
    fun `the user hears what they seek into, once`() =
        playing("a" to everywhere, "b" to emptyList()) {
            listen(1_000)
            player.seek(16_000)
            assertEquals("a 16.0-26.0", listen(10_000))
            player.seek(14_000)
            assertEquals("a 14.0-15.0, a 18.0-19.0", listen(2_000))
            player.seek(0)
            assertEquals("a 0.0-5.0", listen(5_000))
            player.seek(38_000)
            assertEquals("a 38.0-40.0, b 0.0-1.0", listen(3_000))
        }

    @Test
    fun `repeating one song jumps over it each time`() =
        playing("a" to everywhere) {
            player.repeat(Repeat.ONE)
            assertEquals("a 3.0-15.0, a 18.0-37.0, a 3.0-9.0", listen(37_000))
        }

    @Test
    fun `back to the start is after the talk, and again is the song before`() =
        playing("a" to emptyList(), "b" to everywhere) {
            player.next()
            listen(10_000)
            player.previous()
            assertEquals("b 3.0-5.0", listen(2_000))
            player.previous()
            assertEquals("a 0.0-2.0", listen(2_000))
        }

    @Test
    fun `a pause before the talk changes nothing`() =
        playing("a" to everywhere) {
            listen(11_000)
            player.pause()
            listen(1_000)
            assertEquals("", listen(20_000))
            player.resume()
            assertEquals("a 14.0-15.0, a 18.0-20.0", listen(3_000))
        }

    @Test
    fun `stopping at the end of the song stops where its last talk starts`() =
        playing("a" to everywhere, "b" to emptyList()) {
            player.sleep(Sleep.EndOfItem)
            assertEquals("a 3.0-15.0, a 18.0-37.0", listen(60_000))
            assertEquals(Status.PAUSED, player.state.value.status)
            assertEquals("b", player.state.value.current?.item?.id?.value)
        }

    @Test
    fun `talk that leaves almost no song is not believed`() =
        playing("a" to listOf(Talk(0, 9_000), Talk(8_000, 20_000)), "b" to emptyList()) {
            assertEquals("a 0.0-40.0, b 0.0-1.0", listen(41_000))
        }

    @Test
    fun `pieces that touch make one jump, and crumbs make none`() =
        playing(
            "a" to
                listOf(
                    Talk(400, 2_000),
                    Talk(2_500, 4_000),
                    Talk(20_000, 20_500),
                    Talk(36_000, 39_500),
                ),
            "b" to emptyList(),
        ) {
            assertEquals("a 4.0-36.0, b 0.0-2.0", listen(34_000))
        }

    @Test
    fun `the last talk ends the song when nobody knows how long it lasts`() {
        for (mpv in listOf(false, true)) runTest {
            val talk = mapOf("a" to listOf(Talk(37_000, 40_000)))
            val room = Room(this, harness, talk, mpv)
            room.play(track("a", durationMs = null), track("b", durationMs = null))
            assertEquals("a 0.0-37.0, b 0.0-3.0", room.listen(40_000))
            assertEquals(listOf("a", "b"), room.opened)
        }
    }

    private suspend fun TestScope.told(
        durationMs: Long?,
        talk: Talk,
        positionMs: Long,
        block: suspend (FakeSound, QueuePlayer, Long) -> Unit,
    ) {
        val sound = FakeSound()
        val opener = FakeOpener { id, _ ->
            Answer.Ok(
                Playable(Media(id.value), talk = listOf(talk).takeIf { id.value == "a" }.orEmpty()),
            )
        }
        val player = harness.run { player(sound, opener) }
        player.restored()
        player.play(listOf(track("a", durationMs = durationMs), track("b")))
        val load = sound.awaitLoads(1).single().load
        sound.emit(SoundEvent.Moved(load, 0, positionMs, true))
        runCurrent()
        block(sound, player, load)
    }

    @Test
    fun `a song that ends before the last jump is done`() = runTest {
        told(durationMs = 100_000, Talk(90_000, 100_000), positionMs = 89_900) { sound, _, load ->
            advanceTimeBy(150)
            runCurrent()
            assertEquals(100_000, sound.seeks.single().positionMs)
            sound.emit(SoundEvent.Ended(load, 0))
            runCurrent()
            assertEquals("b", sound.awaitLoads(2).last().media.location)
        }
    }

    @Test
    fun `the real length is believed at once`() = runTest {
        told(durationMs = null, Talk(10_000, 35_000), positionMs = 9_600) { sound, _, load ->
            sound.emit(SoundEvent.Length(load, 40_000))
            advanceTimeBy(450)
            runCurrent()
            assertEquals(emptyList(), sound.seeks)
        }
        told(durationMs = 40_000, Talk(10_000, 35_000), positionMs = 9_600) { sound, _, load ->
            sound.emit(SoundEvent.Length(load, 200_000))
            advanceTimeBy(450)
            runCurrent()
            assertEquals(35_000, sound.seeks.single().positionMs)
        }
    }

    @Test
    fun `a song heard without its talk counts as played`() = runTest {
        val starts = listOf(0L, 9_450L, 17_400L, 25_350L, 33_300L)
        val talk = starts.map { Talk(it, if (it == 0L) 3_000 else it + 1_500) }
        val room = Room(this, harness, mapOf("a" to talk), mpv = false)
        room.play(track("a", durationMs = LifelikeSound.LENGTH))
        room.listen(40_000)
        room.player.flush()
        val played = harness.database.use { playQueries.plays().executeAsList() }.single().played_ms
        assertTrue(played in 30_500..31_100, "$played")
    }

    @Test
    fun `what remains does not count the talk, nor what is after the end`() = runTest {
        val skipper = TalkSkipper(backgroundScope, {}, { 240_000 }, {})
        skipper.reset(listOf(Talk(100_000, 110_000), Talk(230_000, 400_000)))
        assertEquals(20_000, skipper.aheadMs(10_000))
        assertEquals(10_000, skipper.aheadMs(120_000))
    }
}
