package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.ItemId
import org.vehicoule.api.Repeat
import org.vehicoule.api.Source
import org.vehicoule.api.Status
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.itemId
import org.vehicoule.engine.items
import org.vehicoule.engine.keep

@OptIn(ExperimentalCoroutinesApi::class)
class SessionTest {
    private val harness = PlaybackHarness()

    @AfterTest
    fun clean() {
        runBlocking { harness.close() }
    }

    @Test
    fun `position is written every 5 s while playing and at once on pause, seek, change, stop`() =
        runTest {
            val sound = FakeSound()
            val player = harness.run { player(sound = sound) }
            val (a, b) = listOf(track("a"), track("b"))
            player.restored()

            player.play(listOf(a, b))
            val loadA = sound.awaitLoads(1).single().load
            sound.emit(SoundEvent.Moved(loadA, 0, 0, true))
            player.state.first { it.status == Status.PLAYING }
            player.flush()

            // Before 5 s elapsed: position is not written yet.
            advanceTimeBy(2_000)
            sound.emit(SoundEvent.Moved(loadA, 0, 2_000, true))
            runCurrent()
            harness.database.use {}
            assertEquals(0L, harness.readSession()?.positionMs)

            // At 5 s elapsed while playing: position is written automatically.
            advanceTimeBy(3_000)
            sound.emit(SoundEvent.Moved(loadA, 0, 5_000, true))
            runCurrent()
            val periodic = harness.awaitSession { (it?.positionMs ?: 0L) >= 5_000L }
            assertEquals(5_000L, periodic?.positionMs)

            // Seek writes at once without waiting 5 s.
            player.seek(33_000)
            val seek1 = sound.awaitSeeks(1).last().seek
            sound.emit(SoundEvent.Moved(loadA, seek1, 33_000, true))
            val afterSeek = harness.awaitSession { it?.positionMs == 33_000L }
            assertEquals(33_000L, afterSeek?.positionMs)

            // Pause writes at once without waiting 5 s.
            advanceTimeBy(1_000)
            sound.emit(SoundEvent.Moved(loadA, seek1, 34_000, true))
            runCurrent()
            player.pause()
            sound.emit(SoundEvent.Moved(loadA, seek1, 34_000, false))
            val afterPause = harness.awaitSession { it?.positionMs == 34_000L }
            assertEquals(34_000L, afterPause?.positionMs)

            // Track change writes new entry_id at once.
            val entryB = player.queue.value.entries[1].id
            player.next()
            val loadB = sound.awaitLoads(2).last().load
            sound.emit(SoundEvent.Moved(loadB, 0, 12_000, true))
            player.state.first { it.current?.item?.id == b.id && it.clock.positionMs == 12_000L }
            val afterChange = harness.awaitSession { it?.entryId == entryB.value }
            assertEquals(entryB.value, afterChange?.entryId)

            // Stop writes position at once.
            player.stop()
            val afterStop = harness.awaitSession { it?.positionMs == 12_000L }
            assertEquals(12_000L, afterStop?.positionMs)
        }

    @Test
    fun `5000 entries are written in one transaction and saving a position writes one row`() =
        runTest {
            val sound = FakeSound(autoStart = true)
            val player = harness.run { player(sound = sound) }
            player.restored()

            val observedSizes = mutableListOf<Int>()
            var queueNotifies = 0
            val watcher =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    harness.database
                        .watch("queue_entry") { ++queueNotifies }
                        .collect {
                            observedSizes += harness.readQueueEntries().size
                        }
                }
            runCurrent()
            harness.database.use {}

            val many = (1..5_000).map { track("m$it") }
            player.play(many)
            player.state.first { it.status == Status.PLAYING }
            player.flush()

            assertEquals(5_000, harness.readQueueEntries().size)
            assertTrue(
                observedSizes.all { it == 0 || it == 5_000 },
                "observed partial queue sizes: $observedSizes",
            )

            // Saving position must not rewrite queue_entry.
            val queueNotifiesBefore = queueNotifies
            player.seek(22_000)
            player.pause()
            player.flush()
            watcher.cancel()

            assertEquals(22_000L, harness.readSession()?.positionMs)
            assertEquals(queueNotifiesBefore, queueNotifies)
        }

    @Test
    fun `session restores entries, IDs, both orders, current, position, shuffle, repeat silently`() =
        runTest {
            val (a, b) = listOf(track("a"), track("b"))
            val scope1 = harness.childScope(backgroundScope.coroutineContext)
            val sound1 = FakeSound(autoStart = true)
            val p1 = harness.run { player(sound = sound1, random = Random(4), scope = scope1) }
            p1.restored()

            p1.play(listOf(a, b, a), startAt = 2)
            p1.state.first { it.status == Status.PLAYING }
            val originalIds = p1.queue.value.entries.map { it.id }
            val currentId = originalIds[2]

            p1.shuffle(true)
            p1.repeat(Repeat.ALL)
            p1.state.first { it.shuffled && it.repeat == Repeat.ALL }
            val shuffledIds = p1.queue.value.entries.map { it.id }

            p1.seek(48_000)
            p1.state.first { it.clock.positionMs == 48_000L }
            p1.flush()
            scope1.cancel()
            scope1.coroutineContext.job.join()

            // Cold restart with fresh doubles: nothing is opened, no sound, no radio.
            val sound2 = FakeSound()
            val opener2 = FakeOpener()
            val radio2 = FakeRadio()
            val p2 = harness.run { player(sound = sound2, opener = opener2, radio = radio2) }
            p2.restored()

            assertEquals(shuffledIds, p2.queue.value.entries.map { it.id })
            assertEquals(0, p2.queue.value.current)
            assertEquals(currentId, p2.state.value.current?.id)
            assertEquals(48_000L, p2.state.value.clock.positionMs)
            assertEquals(0f, p2.state.value.clock.speed)
            assertEquals(true, p2.state.value.shuffled)
            assertEquals(Repeat.ALL, p2.state.value.repeat)
            assertEquals(Status.PAUSED, p2.state.value.status)
            assertEquals(0, opener2.calls.value.size)
            assertEquals(0, radio2.calls.value.size)
            assertEquals(0, sound2.calls.value.size)

            // Turning shuffle off restores the saved original order around the same entry.
            p2.shuffle(false)
            p2.state.first { !it.shuffled }
            assertEquals(originalIds, p2.queue.value.entries.map { it.id })
            assertEquals(2, p2.queue.value.current)
            assertEquals(currentId, p2.state.value.current?.id)

            // resume() loads at the restored position.
            p2.resume()
            val load = sound2.awaitLoads(1).single()
            assertEquals(48_000L, load.startMs)
            assertEquals(true, load.play)
        }

    @Test
    fun `closing before restoration finishes does not erase the saved queue`() = runTest {
        val (a, b) = listOf(track("a"), track("b"))
        val scope1 = harness.childScope(backgroundScope.coroutineContext)
        val p1 = harness.run { player(sound = FakeSound(autoStart = true), scope = scope1) }
        p1.restored()
        p1.play(listOf(a, b))
        p1.state.first { it.status == Status.PLAYING }
        p1.seek(19_000)
        p1.flush()
        scope1.cancel()
        scope1.coroutineContext.job.join()

        // Start player 2 and shut it down at once before restored() runs.
        val scope2 = harness.childScope(backgroundScope.coroutineContext)
        val p2 = harness.run { player(sound = FakeSound(), scope = scope2) }
        p2.flush()
        scope2.cancel()
        scope2.coroutineContext.job.join()

        // Saved queue and position must still be intact for player 3.
        val p3 = harness.run { player(sound = FakeSound()) }
        p3.restored()
        assertEquals(listOf(a.id, b.id), p3.queue.value.entries.map { it.item.id })
        assertEquals(19_000L, p3.state.value.clock.positionMs)
    }

    @Test
    fun `play called before restoration finishes wins over the saved session`() = runTest {
        val (oldTrack, freshTrack) = listOf(track("old"), track("fresh"))
        val scope1 = harness.childScope(backgroundScope.coroutineContext)
        val p1 = harness.run { player(sound = FakeSound(autoStart = true), scope = scope1) }
        p1.restored()
        p1.play(listOf(oldTrack))
        p1.state.first { it.status == Status.PLAYING }
        p1.flush()
        scope1.cancel()
        scope1.coroutineContext.job.join()

        val opener2 = FakeOpener()
        val p2 = harness.run { player(sound = FakeSound(autoStart = true), opener = opener2) }
        p2.play(listOf(freshTrack))
        p2.restored()
        p2.state.first { it.status == Status.PLAYING && it.current?.item?.id == freshTrack.id }
        p2.flush()

        assertEquals(listOf(freshTrack.id), p2.queue.value.entries.map { it.item.id })
        assertTrue(opener2.calls.value.none { it.item == oldTrack.id })
        assertEquals(listOf(freshTrack.id.value), harness.readQueueEntries().map { it.itemId })
    }

    @Test
    fun `spurious 0 ms on resume is hidden and not saved until within 1500 ms or 500 ms playing`() =
        runTest {
            val a = track("a")
            val scope1 = harness.childScope(backgroundScope.coroutineContext)
            val p1 = harness.run { player(sound = FakeSound(autoStart = true), scope = scope1) }
            p1.restored()
            p1.play(listOf(a))
            p1.state.first { it.status == Status.PLAYING }
            p1.seek(42_000)
            p1.pause()
            p1.flush()
            scope1.cancel()
            scope1.coroutineContext.job.join()

            // Path A: opens when position arrives within 1.5 s of wanted 42_000.
            val scope2 = harness.childScope(backgroundScope.coroutineContext)
            val sound2 = FakeSound()
            val p2 = harness.run { player(sound = sound2, scope = scope2) }
            p2.restored()
            p2.resume()
            val load2 = sound2.awaitLoads(1).single().load

            sound2.emit(SoundEvent.Moved(load2, 0, 0, true))
            runCurrent()
            assertEquals(42_000L, p2.state.value.clock.positionMs)
            p2.flush()
            assertEquals(42_000L, harness.readSession()?.positionMs)

            sound2.emit(SoundEvent.Moved(load2, 0, 40_600, true))
            p2.state.first { it.clock.positionMs == 40_600L }
            scope2.cancel()
            scope2.coroutineContext.job.join()

            // Path B: opens after 500 ms of playing.
            val sound3 = FakeSound()
            val p3 = harness.run { player(sound = sound3) }
            p3.restored()
            p3.resume()
            val load3 = sound3.awaitLoads(1).single().load
            val target = p3.state.value.clock.positionMs
            assertTrue(target >= 40_000L)

            sound3.emit(SoundEvent.Moved(load3, 0, 0, true))
            advanceTimeBy(200)
            sound3.emit(SoundEvent.Moved(load3, 0, 0, true))
            runCurrent()
            assertEquals(target, p3.state.value.clock.positionMs)

            advanceTimeBy(400)
            sound3.emit(SoundEvent.Moved(load3, 0, 600, true))
            p3.state.first { it.clock.positionMs == 600L }
        }

    @Test
    fun `session saved when ended restores as ENDED and resume starts from 0 of first entry`() =
        runTest {
            val (a, b) = listOf(track("a"), track("b"))
            val scope1 = harness.childScope(backgroundScope.coroutineContext)
            val sound1 = FakeSound(autoStart = true)
            val p1 = harness.run { player(sound = sound1, scope = scope1) }
            p1.restored()

            p1.play(listOf(a, b), startAt = 1)
            p1.state.first { it.status == Status.PLAYING && it.current?.item?.id == b.id }
            sound1.emit(SoundEvent.Ended(sound1.loads.last().load, 0))
            p1.state.first { it.status == Status.ENDED }
            p1.flush()
            scope1.cancel()
            scope1.coroutineContext.job.join()

            val sound2 = FakeSound()
            val p2 = harness.run { player(sound = sound2) }
            p2.restored()
            assertEquals(Status.ENDED, p2.state.value.status)
            assertEquals(0, sound2.loads.size)

            p2.resume()
            val load = sound2.awaitLoads(1).single()
            assertEquals("file:///a.ogg", load.media.location)
            assertEquals(0L, load.startMs)
            assertEquals(true, load.play)
            assertEquals(0, p2.queue.value.current)
        }

    @Test
    fun `session saved within 3 s of the end resumes at 0 while earlier positions keep their place`() =
        runTest {
            val a = track("a", durationMs = 60_000)

            // 57_000 ms (3 s remaining): resumes at 0.
            val scope1 = harness.childScope(backgroundScope.coroutineContext)
            val p1 = harness.run { player(sound = FakeSound(autoStart = true), scope = scope1) }
            p1.restored()
            p1.play(listOf(a))
            p1.state.first { it.status == Status.PLAYING }
            p1.seek(57_000)
            p1.pause()
            p1.flush()
            scope1.cancel()
            scope1.coroutineContext.job.join()

            val scope2 = harness.childScope(backgroundScope.coroutineContext)
            val sound2 = FakeSound()
            val p2 = harness.run { player(sound = sound2, scope = scope2) }
            p2.restored()
            p2.resume()
            assertEquals(0L, sound2.awaitLoads(1).single().startMs)
            scope2.cancel()
            scope2.coroutineContext.job.join()

            // 56_000 ms (4 s remaining): resumes at 56_000.
            val scope3 = harness.childScope(backgroundScope.coroutineContext)
            val p3 = harness.run { player(sound = FakeSound(autoStart = true), scope = scope3) }
            p3.restored()
            p3.play(listOf(a))
            p3.state.first { it.status == Status.PLAYING }
            p3.seek(56_000)
            p3.pause()
            p3.flush()
            scope3.cancel()
            scope3.coroutineContext.job.join()

            val sound4 = FakeSound()
            val p4 = harness.run { player(sound = sound4) }
            p4.restored()
            p4.resume()
            assertEquals(56_000L, sound4.awaitLoads(1).single().startMs)
        }

    @Test
    fun `queue items get a row with Tables keep and entries point to its ID`() = runTest {
        // Pre-associate a source with an existing local item ID, like a matched item.
        val existingId = ItemId("existing-local")
        val matchedSource = Source("north", "matched-1")
        harness.database.use {
            keep(track(existingId.value, title = "Existing"))
            sourceQueries.put(matchedSource.plugin, matchedSource.id, existingId.value, "match")
        }

        val freshSource = Source("north", "fresh-1")
        val freshItem =
            track(
                id = itemId(freshSource).value,
                title = "Fresh Song",
                creators = listOf(Creator("Ana")),
                codes = Codes(isrc = "ZZNOR2600001"),
                source = freshSource,
            )
        val matchedItem =
            track(
                id = itemId(matchedSource).value,
                title = "Matched Song",
                source = matchedSource,
            )

        val player = harness.run { player(sound = FakeSound(autoStart = true)) }
        player.restored()
        player.play(listOf(freshItem, matchedItem))
        player.state.first { it.status == Status.PLAYING }
        player.flush()

        val savedRows = harness.readQueueEntries()
        assertEquals(listOf(freshItem.id.value, existingId.value), savedRows.map { it.itemId })

        val storedFresh = harness.database.use { items(listOf(freshItem.id)).single() }
        assertEquals("Fresh Song", storedFresh.title)
        assertEquals("ZZNOR2600001", storedFresh.codes.isrc)
    }
}
