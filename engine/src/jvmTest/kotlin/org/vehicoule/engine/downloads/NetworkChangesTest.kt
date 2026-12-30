package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem
import org.vehicoule.engine.Connection

class NetworkChangesTest {
    @Test
    fun `waiting offline and on metered data makes no request until permitted`() = downloadsTest {
        val song = item()
        network.connection.value = Connection.NONE
        downloads.start(song)
        downloads.states.first {
            it[song.id]?.let { row ->
                row.status == DownloadStatus.WAITING && row.problem == Problem.OFFLINE
            } == true
        }
        network.connection.value = Connection.METERED
        assertNull(status(song.id, DownloadStatus.WAITING_FOR_WIFI).problem)
        assertTrue(server.http.requests.isEmpty())
        engine.settings.run { set(values.value.copy(downloadOnMobileData = true)) }
        done(song.id)
        onlyFile(original(song.title))
    }

    @Test
    fun `repeated losses during reading close the reply and spend no attempts`() = downloadsTest {
        val song = item()
        val bytes = original("long", 8 * CHUNK)
        val gates = List(6) { Gate() }
        server.respond = { call ->
            Response(
                bytes,
                beforeRead = {
                    if (it == call.offset + CHUNK) gates.getOrNull(call.number - 1)?.stop()
                },
            )
        }
        downloads.start(song)
        for ((i, gate) in gates.withIndex()) {
            gate.reached.await()
            val n = server.calls.size
            if (i % 2 == 0) {
                network.connection.value = Connection.NONE
                downloads.states.first {
                    it[song.id]?.let { row ->
                        row.status == DownloadStatus.WAITING && row.problem == Problem.OFFLINE
                    } == true
                }
            } else {
                network.connection.value = Connection.METERED
                assertNull(status(song.id, DownloadStatus.WAITING_FOR_WIFI).problem)
            }
            assertEquals(i + 1, n)
            gate.release()
            network.connection.value = Connection.FREE
        }
        done(song.id)
        assertTrue(server.calls.take(gates.size).all { it.reply.closed })
        assertEquals((0..6).map { it * CHUNK }, server.calls.map { it.offset })
        onlyFile(bytes)
    }

    @Test
    fun `turning off permission on a metered network stops a running download`() = downloadsTest {
        val song = item()
        engine.settings.run { set(values.value.copy(downloadOnMobileData = true)) }
        network.connection.value = Connection.METERED
        val gate = Gate()
        server.respond = {
            Response(original(it.key), beforeRead = { at -> if (at == CHUNK) gate.stop() })
        }
        downloads.start(song)
        gate.reached.await()
        engine.settings.run { set(values.value.copy(downloadOnMobileData = false)) }
        assertNull(status(song.id, DownloadStatus.WAITING_FOR_WIFI).problem)
        gate.release()
        network.connection.value = Connection.FREE
        done(song.id)
        assertEquals(2, server.calls.size)
        onlyFile(original(song.title))
    }
}
