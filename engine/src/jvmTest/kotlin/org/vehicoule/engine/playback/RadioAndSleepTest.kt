package org.vehicoule.engine.playback

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.EntryId
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Next
import org.vehicoule.api.Problem
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.engine.Database
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.Media
import org.vehicoule.engine.Playable
import org.vehicoule.engine.SoundEvent

@OptIn(ExperimentalCoroutinesApi::class)
class RadioAndSleepTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `playRadio plays seed at once, deduplicates, and refills when fewer than 5 remain`() =
        runTest {
            val seed = track("seed")
            val r1 = track("r1")
            val r2 = track("r2")
            val r3 = track("r3")
            val r4 = track("r4")
            val r5 = track("r5")
            val r6 = track("r6")
            val page1Gate = CompletableDeferred<Answer<ItemList>>()
            val radio = FakeRadio { _, next ->
                when (next) {
                    null -> page1Gate.await()
                    Next("p2") -> Answer.Ok(ItemList(listOf(r2, r6), next = Next("p3")))
                    else -> Answer.Ok(ItemList(emptyList()))
                }
            }
            val player = harness.run { player(sound = FakeSound(autoStart = true), radio = radio) }

            player.playRadio(seed)
            // Seed starts playing immediately while radio call is still pending.
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == seed.id }
            assertEquals(listOf(seed.id), player.queue.value.entries.map { it.item.id })
            radio.awaitCalls(1)

            // Page 1 has duplicates (seed, r1 twice) plus 5 unique items -> 5 remain, no refill
            // yet.
            page1Gate.complete(
                Answer.Ok(ItemList(listOf(seed, r1, r2, r1, r3, r4, r5), Next("p2"))),
            )
            player.queue.first { it.entries.size == 6 }
            assertEquals(
                listOf(seed.id, r1.id, r2.id, r3.id, r4.id, r5.id),
                player.queue.value.entries.map { it.item.id },
            )
            runCurrent()
            assertEquals(1, radio.calls.value.size)

            // Advance once: 4 entries remain after current (< 5) -> requests page 2 with
            // Next("p2").
            player.next()
            radio.awaitCalls(2)
            assertEquals(Next("p2"), radio.calls.value[1].next)
            player.queue.first { it.entries.size == 7 }
            assertEquals(r6.id, player.queue.value.entries.last().item.id)
        }

    @Test
    fun `radio stops asking after failure, empty answer, or play and failure never stops music`() =
        runTest {
            val seed = track("seed")
            val (r1, r2, other) = listOf(track("r1"), track("r2"), track("other"))

            var calls = 0
            val radioFail = FakeRadio { _, _ ->
                calls++
                if (calls == 1) Answer.Ok(ItemList(listOf(r1, r2), Next("p2")))
                else Answer.Failed(Problem.OFFLINE)
            }
            val player = harness.run {
                player(sound = FakeSound(autoStart = true), radio = radioFail)
            }
            player.playRadio(seed)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == seed.id }
            radioFail.awaitCalls(2)
            runCurrent()
            assertEquals(Status.PLAYING, player.state.value.status)

            val callsAfterFailure = radioFail.calls.value.size
            player.next()
            player.state.first { it.current?.item?.id == r1.id }
            runCurrent()
            assertEquals(callsAfterFailure, radioFail.calls.value.size)

            // Empty answer stops asking.
            val radioEmpty = FakeRadio { _, _ -> Answer.Ok(ItemList(emptyList(), Next("more"))) }
            val harness2 = PlaybackHarness()
            try {
                val p2 = harness2.run {
                    player(sound = FakeSound(autoStart = true), radio = radioEmpty)
                }
                p2.playRadio(seed)
                p2.state.first { it.status == Status.PLAYING }
                radioEmpty.awaitCalls(1)
                p2.addLast(listOf(r1, r2))
                p2.next()
                p2.state.first { it.current?.item?.id == r1.id }
                runCurrent()
                assertEquals(1, radioEmpty.calls.value.size)
            } finally {
                harness2.close()
            }

            // Calling play() stops the radio session and drops late radio results.
            val lateGate = CompletableDeferred<Answer<ItemList>>()
            val radioLate = FakeRadio { _, _ -> lateGate.await() }
            val harness3 = PlaybackHarness()
            try {
                val p3 = harness3.run {
                    player(sound = FakeSound(autoStart = true), radio = radioLate)
                }
                p3.playRadio(seed)
                radioLate.awaitCalls(1)
                p3.play(listOf(other))
                p3.state.first { it.current?.item?.id == other.id && it.status == Status.PLAYING }
                lateGate.complete(Answer.Ok(ItemList(listOf(r1, r2), Next("p2"))))
                runCurrent()
                assertEquals(listOf(other.id), p3.queue.value.entries.map { it.item.id })
                assertEquals(1, radioLate.calls.value.size)
            } finally {
                harness3.close()
            }
        }

    @Test
    fun `playList loads entries in position order from startAt or first and ignores unknown list`() =
        runTest {
            val (a, b) = listOf(track("a"), track("b"))
            val listId = ItemId("list-1")
            val (e1, e2, e3) = listOf(EntryId("e1"), EntryId("e2"), EntryId("e3"))
            harness.ensureSchema()
            // Inserted out of position order, with duplicate track a.
            harness.insertUserList(
                listId,
                "Night Drive",
                listOf(Triple(e3, a, 20L), Triple(e1, a, 0L), Triple(e2, b, 10L)),
            )

            val player = harness.run { player(sound = FakeSound(autoStart = true)) }
            player.restored()

            player.playList(listId)
            player.state.first { it.status == Status.PLAYING }
            assertEquals(listOf(a.id, b.id, a.id), player.queue.value.entries.map { it.item.id })
            assertEquals(0, player.queue.value.current)

            // startAt picks the exact entry (third position, second copy of a).
            player.playList(listId, startAt = e3)
            val third = player.queue.first { it.current == 2 }.entries[2]
            player.state.first { it.current?.id == third.id && it.status == Status.PLAYING }
            assertEquals(a.id, third.item.id)

            // Shuffled without a start, it begins anywhere.
            val starts =
                List(20) {
                    player.playList(listId, shuffled = true)
                    val before = player.queue.value
                    player.queue.first { it !== before }.entries.first().item.id
                }
            assertEquals(setOf(a.id, b.id), starts.toSet())
            player.state.first { it.status == Status.PLAYING }

            // Unknown list leaves current queue and playback untouched.
            val beforeEntries = player.queue.value.entries
            player.playList(ItemId("missing-list"))
            runCurrent()
            harness.database.use {}
            assertEquals(beforeEntries, player.queue.value.entries)
            assertEquals(Status.PLAYING, player.state.value.status)
        }

    @Test
    fun `sleep After pauses after real time elapses, resets to null, and can be cancelled`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val (a, b) = listOf(track("a"), track("b"))
            val player = harness.run { player(sound = sound) }

            player.play(listOf(a, b))
            player.state.first { it.status == Status.PLAYING }

            // Its age is told by the clock of this computer: a margin, not the exact moment.
            val timer = Sleep.After(10.seconds)
            player.sleep(timer)
            player.state.first { it.sleep == timer }

            // Measured in real (elapsed) time even across pause/resume and track change.
            advanceTimeBy(4_000)
            player.pause()
            player.state.first { it.status == Status.PAUSED }
            advanceTimeBy(3_000)
            player.resume()
            player.state.first { it.status == Status.PLAYING }
            player.next()
            player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }

            advanceTimeBy(2_500)
            runCurrent()
            assertEquals(Status.PLAYING, player.state.value.status)
            assertEquals(timer, player.state.value.sleep)

            advanceTimeBy(500)
            player.state.first { it.status == Status.PAUSED && it.sleep == null }

            // Cancelling with null stops the timer from firing.
            player.resume()
            player.state.first { it.status == Status.PLAYING }
            val cancelled = Sleep.After(5.seconds)
            player.sleep(cancelled)
            player.state.first { it.sleep == cancelled }
            player.sleep(null)
            player.state.first { it.sleep == null }
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(Status.PLAYING, player.state.value.status)
        }

    @Test
    fun `a sleep timer made earlier ends earlier`() = runTest {
        val player = harness.run { player() }
        player.play(listOf(track("a")))
        player.state.first { it.status == Status.PLAYING }
        player.sleep(Sleep.After(10.minutes, TimeSource.Monotonic.markNow() - 9.minutes))
        advanceTimeBy(50.seconds)
        runCurrent()
        assertEquals(Status.PLAYING, player.state.value.status)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(Status.PAUSED, player.state.value.status)
    }

    @Test
    fun `sleep EndOfItem pauses at 0 of next or ENDED, clears on fire, and survives manual next`() =
        runTest {
            val sound = FakeSound()
            val (a, b, c) = listOf(track("a"), track("b"), track("c"))
            val player = harness.run { player(sound = sound) }

            player.play(listOf(a, b, c))
            val loadA = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(loadA, 0, 0, true))
            player.state.first { it.status == Status.PLAYING }
            sound.awaitPrepares(1)

            player.sleep(Sleep.EndOfItem)
            player.state.first { it.sleep == Sleep.EndOfItem }
            sound.calls.first { calls ->
                calls.filterIsInstance<SoundCall.Prepare>().lastOrNull()?.media == null
            }

            // Manual next keeps EndOfItem active for the new item.
            player.next()
            val loadB = sound.awaitLoads(2).last().load
            sound.emit(SoundEvent.Moved(loadB, 0, 0, true))
            player.state.first { it.current?.item?.id == b.id && it.status == Status.PLAYING }
            assertEquals(Sleep.EndOfItem, player.state.value.sleep)

            // Natural end of B pauses at 0 of C and clears sleep to null.
            sound.emit(SoundEvent.Ended(loadB, 0))
            player.state.first {
                it.current?.item?.id == c.id && it.status == Status.PAUSED && it.sleep == null
            }
            assertEquals(0L, player.state.value.clock.positionMs)

            // On last track, natural end with EndOfItem becomes ENDED and clears sleep.
            player.resume()
            val loadC =
                (sound.awaitCall { it is SoundCall.Load && it.media.location == "file:///c.ogg" }
                        as SoundCall.Load)
                    .load
            sound.emit(SoundEvent.Moved(loadC, 0, 0, true))
            player.state.first { it.status == Status.PLAYING }
            player.sleep(Sleep.EndOfItem)
            player.state.first { it.sleep == Sleep.EndOfItem }
            sound.emit(SoundEvent.Ended(loadC, 0))
            player.state.first { it.status == Status.ENDED && it.sleep == null }
        }

    @Test
    fun `exceptions in Opener, Radio, Sound or database never throw and never kill the player`() =
        runTest {
            var openerBoom = true
            val opener = FakeOpener { id, _ ->
                if (openerBoom) throw RuntimeException("opener boom")
                Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
            }
            val radio = FakeRadio { _, _ -> throw RuntimeException("radio boom") }
            var soundBoom = false
            val sound = FakeSound(autoStart = true)
            sound.onCall = {
                if (soundBoom) throw RuntimeException("sound boom")
            }

            val player = harness.run { player(sound = sound, opener = opener, radio = radio) }
            val (a, b) = listOf(track("a"), track("b"))

            player.play(listOf(a))
            player.state.first { it.problem != null }

            openerBoom = false
            player.playRadio(a)
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }

            soundBoom = true
            player.play(listOf(b))
            runCurrent()
            soundBoom = false
            player.play(listOf(a))
            player.state.first { it.status == Status.PLAYING && it.current?.item?.id == a.id }

            // Database pointing to a directory throws on open: player must still work.
            val brokenDb = Database(harness.folder.path)
            val brokenScope = harness.childScope(backgroundScope.coroutineContext)
            val resilient =
                QueuePlayer(
                    database = brokenDb,
                    opener = FakeOpener(),
                    radio = FakeRadio(),
                    inside = FakeInside(),
                    sound = FakeSound(autoStart = true),
                    connection = FakeNetwork().connection,
                    scope = brokenScope,
                    now = { harness.run { nowMs() } },
                )
            try {
                resilient.restored()
                resilient.play(listOf(a))
                resilient.state.first {
                    it.status == Status.PLAYING && it.current?.item?.id == a.id
                }
                resilient.flush()
            } finally {
                brokenDb.close()
            }
        }

    @Test
    fun `a radio that finds nothing says why, and the song goes on`() = runTest {
        val answers =
            mapOf(
                Answer.Failed(Problem.TOO_MANY_REQUESTS) to Problem.TOO_MANY_REQUESTS,
                Answer.Ok(ItemList(emptyList(), Next("more"))) to Problem.NOT_FOUND,
                Answer.Ok(ItemList(listOf(track("seed")))) to Problem.NOT_FOUND,
            )
        for ((answer, problem) in answers) {
            val sound = FakeSound(autoStart = true)
            val radio = FakeRadio { _, _ -> answer }
            val player = harness.run { player(sound = sound, radio = radio) }
            player.playRadio(track("seed"))
            runCurrent()
            sound.emit(SoundEvent.Moved(sound.loads.last().load, 0, 1_000, true))
            runCurrent()
            val state = player.state.value
            assertEquals(Status.PLAYING, state.status)
            assertEquals(problem, state.problem)
            assertNull(state.failed)
        }
    }

    @Test
    fun `a radio that finds nothing more is silent`() = runTest {
        val radio = FakeRadio { _, next ->
            if (next == null) Answer.Ok(ItemList(listOf(track("r1")), Next("p2")))
            else Answer.Failed(Problem.OFFLINE)
        }
        val player = harness.run { player(radio = radio) }
        player.playRadio(track("seed"))
        runCurrent()
        assertEquals(2, radio.calls.value.size)
        assertEquals(Status.PLAYING, player.state.value.status)
        assertNull(player.state.value.problem)
    }

    /** The first song of a radio cannot be opened while the rest is still asked for. */
    private suspend fun TestScope.radioWithoutItsFirstSong(
        page: CompletableDeferred<Answer<ItemList>>,
        problem: Problem = Problem.UNAVAILABLE,
    ): QueuePlayer {
        val opener = FakeOpener { id, _ ->
            if (id.value.startsWith("bad")) Answer.Failed(problem)
            else Answer.Ok(Playable(Media("file:///${id.value}.ogg")))
        }
        val player = harness.run {
            player(opener = opener, radio = FakeRadio { _, _ -> page.await() })
        }
        player.playRadio(track("bad"))
        player.state.first { it.problem == problem && it.status == Status.PAUSED }
        return player
    }

    @Test
    fun `a radio whose first song cannot be played goes on with what follows`() = runTest {
        val page = CompletableDeferred<Answer<ItemList>>()
        val player = radioWithoutItsFirstSong(page)
        page.complete(Answer.Ok(ItemList(listOf(track("next")))))
        runCurrent()
        assertEquals("next", player.state.value.current?.item?.id?.value)
        assertEquals(Status.PLAYING, player.state.value.status)
    }

    @Test
    fun `a radio whose first song cannot be played stays silent after a pause`() = runTest {
        val page = CompletableDeferred<Answer<ItemList>>()
        val player = radioWithoutItsFirstSong(page)
        player.pause()
        page.complete(Answer.Ok(ItemList(listOf(track("next")))))
        runCurrent()
        assertEquals(2, player.queue.value.entries.size)
        assertEquals("bad", player.state.value.current?.item?.id?.value)
        assertEquals(Status.PAUSED, player.state.value.status)
    }

    @Test
    fun `a radio where nothing can be played stops after 5 songs`() = runTest {
        var pages = 0
        val opener = FakeOpener { _, _ -> Answer.Failed(Problem.UNAVAILABLE) }
        val radio = FakeRadio { _, _ ->
            delay(1_000)
            Answer.Ok(ItemList(listOf(track("bad${++pages}")), Next("more")))
        }
        val player = harness.run { player(opener = opener, radio = radio) }
        player.playRadio(track("bad"))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(5, opener.calls.value.size)
        assertEquals(Status.PAUSED, player.state.value.status)
    }

    @Test
    fun `what is added after the end of the queue is what plays next`() = runTest {
        val sound = FakeSound(autoStart = true)
        val player = harness.run { player(sound = sound) }
        for (add in listOf(player::addLast, player::addNext)) {
            player.play(listOf(track("a"), track("b")), startAt = 1)
            runCurrent()
            sound.emit(SoundEvent.Ended(sound.loads.last().load, 0))
            player.state.first { it.status == Status.ENDED }

            add(listOf(track("c"), track("d")))
            player.addLast(listOf(track("e")))
            runCurrent()
            assertEquals("c", player.state.value.current?.item?.id?.value)
            assertEquals(Status.PAUSED, player.state.value.status)

            player.resume()
            player.state.first { it.status == Status.PLAYING }
            assertEquals("file:///c.ogg", sound.loads.last().media.location)
            assertEquals(2, player.queue.value.current)
        }
    }
}
