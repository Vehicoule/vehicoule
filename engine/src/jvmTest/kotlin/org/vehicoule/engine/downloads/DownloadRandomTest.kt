package org.vehicoule.engine.downloads

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import org.vehicoule.api.DownloadStatus
import org.vehicoule.engine.Connection
import org.vehicoule.engine.seeds

class DownloadRandomTest {
    private enum class Event {
        CUT,
        KILL,
        PAUSE,
        OFFLINE,
        METERED,
    }

    @Test
    fun `interruptions never change bytes or leave unknown files`() {
        for (seed in seeds(1)) {
            println("SEED=$seed")
            try {
                downloadsTest { interrupt(Random(seed)) }
            } catch (failure: Throwable) {
                throw AssertionError("SEED=$seed", failure)
            }
        }
    }

    private suspend fun DownloadFixture.interrupt(random: Random) {
        val songs = (1..5).map { item("buoy-$it") }
        val expected = songs.associateWith { original(it.title, random.nextInt(48000, 96000)) }
        val events = Event.entries.shuffled(random)
        for ((i, song) in songs.withIndex()) {
            val bytes = expected.getValue(song)
            val plan =
                listOf(events[i]) + List(random.nextInt(1, 4)) { Event.entries.random(random) }
            val stops = Channel<Pair<Event, Gate>>(Channel.UNLIMITED)
            server.respond = { call ->
                val event = plan.getOrNull(call.number - 1)
                val point = call.offset + random.nextInt(1, CHUNK)
                val gate = Gate()
                Response(
                    bytes,
                    chunk = if (event == null) CHUNK else point - call.offset,
                    cut = if (event == Event.CUT) point else null,
                    beforeRead = {
                        if (it == point && event != null && event != Event.CUT) {
                            stops.send(event to gate)
                            gate.stop()
                        }
                    },
                )
            }
            downloads.start(song)
            for (event in plan) {
                if (event == Event.CUT) continue
                val (actual, gate) = stops.receive()
                assertEquals(event, actual)
                when (event) {
                    Event.KILL -> restart(gate)
                    Event.PAUSE -> {
                        downloads.pause(setOf(song.id))
                        status(song.id, DownloadStatus.PAUSED)
                        gate.release()
                        downloads.resume(setOf(song.id))
                    }
                    Event.OFFLINE,
                    Event.METERED -> {
                        val offline = event == Event.OFFLINE
                        network.connection.value =
                            if (offline) Connection.NONE else Connection.METERED
                        status(
                            song.id,
                            if (offline) DownloadStatus.WAITING
                            else DownloadStatus.WAITING_FOR_WIFI,
                        )
                        gate.release()
                        network.connection.value = Connection.FREE
                    }
                    Event.CUT -> error("Cuts have no gate")
                }
            }
            done(song.id)
            assertEquals(plan.size + 1, server.calls.count { it.key == song.title })
            contents(songs.take(i + 1).map { expected.getValue(it) })
        }
        val ids = songs.map { it.id }.toSet()
        assertEquals(ids, states.keys)
        assertTrue(states.values.all { it.status == DownloadStatus.DONE })
        val names = disk.list().keys.associateBy { disk.location(it) }
        for ((i, song) in songs.withIndex()) {
            engine.player.play(listOf(song))
            val location = sound.awaitLoads(i + 1).last().media.location
            assertContentEquals(expected.getValue(song), disk.read(names.getValue(location)))
        }
        downloads.remove(ids)
        gone(ids)
        storage(0)
        assertTrue(disk.list().isEmpty())
    }
}
