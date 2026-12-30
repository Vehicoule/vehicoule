package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.vehicoule.api.Cover
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.plugins.FakeReply

class TransferSafetyTest {
    @Test
    fun `a crash before EOF cannot certify a prefix of exactly the announced size`() =
        downloadsTest {
            val song = item()
            val gate = files.stopAt(Step.WRITTEN)
            val old = original("wrong", CHUNK + 1)
            val fresh = original("new", CHUNK)
            server.respond = {
                if (it.number == 1) Response(old, total = CHUNK)
                else Response(fresh, tag = "\"new\"")
            }
            downloads.start(song)
            gate.reached.await()
            restart(gate)
            done(song.id)
            onlyFile(fresh)
            assertEquals(listOf(0, 0), server.calls.map { it.offset })
        }

    @Test
    fun `a range with a false end and no content length cannot replace the suffix`() =
        downloadsTest {
            val song = item()
            val bytes = original("whole")
            server.respond = {
                when (it.number) {
                    1 -> Response(bytes, cut = 100)
                    2 ->
                        Response(
                            original("wrong"),
                            announceLength = false,
                            contentRange = "bytes 100-109/${bytes.size}",
                        )
                    else -> Response(bytes)
                }
            }
            downloads.start(song)
            done(song.id)
            onlyFile(bytes)
            assertEquals(listOf(0, 100, 0), server.calls.map { it.offset })
        }

    @Test
    fun `a broken quoted tag cannot authorize a splice`() = downloadsTest {
        val song = item()
        val bytes = original("whole")
        server.respond = {
            if (it.number == 1) Response(original("wrong"), tag = "\"broken", cut = 73)
            else Response(bytes, tag = "\"broken")
        }
        downloads.start(song)
        done(song.id)
        onlyFile(bytes)
        assertEquals(listOf(0, 0), server.calls.map { it.offset })
    }

    @Test
    fun `a response with no length still has to deliver the bytes promised by the plugin`() =
        downloadsTest {
            val song = item()
            server.assets = { listOf(Asset(it, bytes = 400)) }
            server.respond = {
                Response(
                    original("short", 120),
                    ignoreRange = true,
                    announceLength = false,
                    tag = null,
                )
            }
            downloads.start(song)
            status(song.id, DownloadStatus.FAILED)
            assertEquals(5, server.calls.size)
        }

    @Test
    fun `an encoded body despite identity is never played`() = downloadsTest {
        val song = item()
        server.http.route("$SITE/file/${song.title}?ticket=1") {
            FakeReply.bytes(original("compressed"), headers = mapOf("content-encoding" to "gzip"))
        }
        downloads.start(song)
        done(song.id)
        onlyFile(original(song.title))
        assertEquals(2, server.opens.size)
    }

    @Test
    fun `a real fetch timeout spends one try and does not accuse the plugin`() = downloadsTest {
        val song = item()
        val address = "$SITE/open/${song.title}"
        server.http.routeFailure(address, HttpFailed.Reason.TIMEOUT)
        downloads.start(song)
        assertEquals(Problem.UNAVAILABLE, status(song.id, DownloadStatus.FAILED).problem)
        assertEquals(5, server.http.requests.count { it.url == address })
        assertEquals(160_000L, now)
    }

    @Test
    fun `a shorter server response cannot overrule the advertised file size`() {
        for (partial in listOf(true, false)) downloadsTest {
            val song = item()
            server.assets = { listOf(Asset(it, bytes = 400)) }
            server.respond = { Response(original("short", 120), ignoreRange = !partial) }
            downloads.start(song)
            status(song.id, DownloadStatus.FAILED)
            assertTrue(disk.list().isEmpty())
        }
    }

    @Test
    fun `a truncated cover never becomes the shared copy`() = downloadsTest {
        val url = "$SITE/cover"
        val song = item().copy(cover = Cover(url))
        server.http.routeBytes(
            url,
            original("part", 100),
            headers = mapOf("content-length" to "200"),
        )
        downloads.start(song)
        done(song.id)
        onlyFile(original(song.title))
    }
}
