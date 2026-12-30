package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem
import org.vehicoule.engine.Connection
import org.vehicoule.engine.plugins.FakeReply

class NetworkChangesTest {
    @Test
    fun `switching networks between tries neither refunds one nor bypasses a rate limit`() =
        downloadsTest {
            val song = item()
            server.respond = { Response(byteArrayOf(), error = if (it.number == 2) 429 else 500) }
            downloads.start(song)
            for (i in 1..2) {
                downloads.states.first {
                    it[song.id]?.status == DownloadStatus.WAITING && server.calls.size == i
                }
                network.connection.value = Connection.NONE
                downloads.states.first { it[song.id]?.problem == Problem.OFFLINE }
                network.connection.value = Connection.FREE
                downloads.states.first { it[song.id]?.problem != Problem.OFFLINE }
            }
            status(song.id, DownloadStatus.FAILED)
            val times = server.calls.map { it.at }
            assertEquals(6, times.size)
            assertEquals(2000L, times[1] - times[0])
            assertTrue(times[2] > times[1])
            assertEquals(8000L, times[3] - times[2])
        }

    @Test
    fun `a busy server can ask to be left alone for longer`() = downloadsTest {
        val song = item()
        server.http.route("$SITE/file/${song.title}?ticket=1") {
            FakeReply(429, mapOf("retry-after" to "3600"))
        }
        downloads.start(song)
        done(song.id)
        assertEquals(3_600_000L, server.calls.single().at)
        assertEquals(2, server.opens.size)
    }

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
