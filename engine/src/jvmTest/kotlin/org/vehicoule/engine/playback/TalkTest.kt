package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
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
        val player = harness.run {
            val opener = FakeOpener { id, _ ->
                Answer.Ok(Playable(Media(id.value), talk = talk[id.value].orEmpty()))
            }
            test.player(sound, opener)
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
            room.player.play(talk.map { track(it.first, durationMs = LifelikeSound.LENGTH) })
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
}
