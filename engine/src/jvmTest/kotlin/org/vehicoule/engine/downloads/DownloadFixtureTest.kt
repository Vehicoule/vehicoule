package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.vehicoule.api.Universe
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Request
import org.vehicoule.engine.makeList

class DownloadFixtureTest {
    @Test
    fun `a power cut stops the writer and reopening keeps the database and prefix`() =
        downloadsTest {
            val list = library.makeList(Universe.MUSIC, "Tide")
            val gate = files.stopAt(Step.WRITTEN)
            val prefix = original("prefix", 79)
            val writer = test.launch {
                files.write("prefix.part").use {
                    it.write(prefix)
                    it.write(byteArrayOf(42))
                }
            }
            gate.reached.await()
            writer.cancel()
            kill(gate)
            writer.join()
            assertContentEquals(prefix, disk.read("prefix.part"))
            boot()
            library.addToList(list, listOf(item()))
            assertEquals(item().id, library.entries(list).first().single().item.id)
        }

    @Test
    fun `the real engine can resolve through the fake and real IO survives virtual time`() =
        downloadsTest {
            val song = item()
            engine.player.play(listOf(song))
            val media = sound.awaitLoads(1).single().media
            val http = assertNotNull(media.http)
            assertEquals("$SITE/file/reed?ticket=1", media.location)
            val bytes = original(song.title)
            server.respond = { Response(bytes, cut = if (it.number == 1) 37 else null) }
            val first = http.send(Request(media.location, headers = mapOf("Range" to "bytes=0-")))
            first.use {
                assertEquals(206, it.status)
                assertContentEquals(bytes.copyOf(37), it.read())
                assertFailsWith<HttpFailed> { it.read() }
            }
            val start = now
            delay(120000)
            assertEquals(120000L, now - start)
            for (tag in listOf(TAG, "\"old\"")) {
                val headers = mapOf("Range" to "bytes=37-", "If-Range" to tag)
                http.send(Request(media.location, headers = headers)).use {
                    val offset = if (tag == TAG) 37 else 0
                    assertEquals(if (tag == TAG) 206 else 200, it.status)
                    assertContentEquals(bytes.copyOfRange(offset, offset + CHUNK), it.read())
                }
            }
        }
}
