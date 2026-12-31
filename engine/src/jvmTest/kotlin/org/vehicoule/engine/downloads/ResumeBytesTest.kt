package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import org.vehicoule.api.DownloadStatus
import org.vehicoule.engine.plugins.headerIgnoreCase

class ResumeBytesTest {
    @Test
    fun `every short prefix and either side of chunk boundaries resume exactly once`() =
        downloadsTest {
            val offsets =
                (0..16).toList() +
                    listOf(CHUNK, 2 * CHUNK, 65536, 102400).flatMap {
                        listOf(it - 1, it, it + 1)
                    } +
                    102418
            for (cut in offsets) {
                val song = item("cut-$cut")
                val bytes = original(song.title, 102419)
                server.respond = { Response(bytes, cut = if (it.number == 1) cut else null) }
                downloads.start(song)
                val state = done(song.id)
                assertEquals(bytes.size.toLong(), state.bytes)
                assertEquals(state.bytes, state.totalBytes)
                onlyFile(bytes)
                val calls = server.calls.filter { it.key == song.title }
                assertEquals(listOf("bytes=0-", "bytes=$cut-"), calls.map { it.range }, "cut $cut")
                assertNull(calls.first().validator)
                if (cut > 0) assertEquals(TAG, calls.last().validator)
                assertEquals(2, calls.map { it.request.url }.distinct().size)
                for (call in calls) {
                    assertEquals("identity", call.request.headerIgnoreCase("Accept-Encoding"))
                    assertEquals("east", call.request.headerIgnoreCase("X-Pier"))
                }
                downloads.remove(setOf(song.id))
                gone(setOf(song.id))
                storage(0)
            }
        }

    @Test
    fun `last modified and equal total replace a missing tag`() = downloadsTest {
        val song = item()
        val bytes = original(song.title)
        server.respond = {
            Response(bytes, tag = null, modified = MODIFIED, cut = if (it.number == 1) 37 else null)
        }
        downloads.start(song)
        done(song.id)
        assertEquals(listOf("bytes=0-", "bytes=37-"), server.calls.map { it.range })
        assertEquals(MODIFIED, server.calls.last().validator)
        onlyFile(bytes)
    }

    @Test
    fun `last modified without a known total cannot validate a prefix`() = downloadsTest {
        val song = item()
        val replacement = original("replacement")
        server.respond = {
            if (it.number == 1)
                Response(
                    original("old"),
                    tag = null,
                    modified = MODIFIED,
                    ignoreRange = true,
                    announceLength = false,
                    cut = 100,
                )
            else Response(replacement, tag = null, modified = MODIFIED)
        }
        downloads.start(song)
        done(song.id)
        assertEquals(listOf("bytes=0-", "bytes=0-"), server.calls.map { it.range })
        assertNull(server.calls.last().validator)
        onlyFile(replacement)
    }

    @Test
    fun `weak or absent validators never keep a prefix`() {
        for (tag in listOf(null, "W/$TAG")) downloadsTest {
            val song = item()
            val replacement = original("replacement")
            server.respond = {
                if (it.number == 1) Response(original("old"), tag = tag, cut = 100)
                else Response(replacement, tag = tag)
            }
            downloads.start(song)
            done(song.id)
            assertEquals(listOf("bytes=0-", "bytes=0-"), server.calls.map { it.range })
            assertNull(server.calls.last().validator)
            onlyFile(replacement)
        }
    }

    @Test
    fun `a full reply to a range replaces the prefix`() = retryWith { it.copy(ignoreRange = true) }

    @Test
    fun `a changed tag even on a partial reply invalidates the prefix`() = retryWith {
        it.copy(tag = "\"second\"", ignoreIfRange = true)
    }

    @Test
    fun `a partial reply that loses its tag invalidates the prefix`() = retryWith {
        it.copy(tag = null, ignoreIfRange = true)
    }

    @Test
    fun `a changed total invalidates the prefix despite the same tag`() =
        retryWith(oldSize = 14000) { it }

    @Test
    fun `a changed total also invalidates a date validator`() =
        retryWith(oldSize = 14000, date = true) { it }

    @Test
    fun `a changed date on a partial reply invalidates the prefix`() =
        retryWith(date = true) {
            it.copy(modified = MODIFIED.replace("2024", "2019"), ignoreIfRange = true)
        }

    @Test
    fun `a wrong range start discards the reply`() = retryWith {
        it.copy(contentRange = "bytes 98-24594/24595")
    }

    @Test fun `an unsatisfiable range starts over`() = retryWith { it.copy(error = 416) }

    private fun retryWith(
        oldSize: Int = original("old").size,
        date: Boolean = false,
        second: (Response) -> Response,
    ) = downloadsTest {
        val song = item()
        val fresh = original("fresh")
        val response =
            if (date) Response(fresh, tag = null, modified = MODIFIED) else Response(fresh)
        server.respond = {
            when (it.number) {
                1 -> response.copy(body = original("old", oldSize), total = oldSize, cut = 99)
                2 -> second(response)
                else -> response
            }
        }
        downloads.start(song)
        done(song.id)
        assertEquals("bytes=99-", server.calls[1].range)
        assertEquals(if (date) MODIFIED else TAG, server.calls[1].validator)
        val ranges = server.calls.map { it.range }
        if (!second(response).ignoreRange || ranges.size > 2)
            assertEquals(listOf("bytes=0-", "bytes=99-", "bytes=0-"), ranges)
        onlyFile(fresh)
    }

    @Test
    fun `a 200 reply with a new size and the same date does not wedge the download`() =
        changedOnFullReply(tag = null, modified = MODIFIED)

    @Test
    fun `a 200 reply with a new size and the same tag does not wedge the download`() =
        changedOnFullReply(tag = TAG, modified = null)

    private fun changedOnFullReply(tag: String?, modified: String?) = downloadsTest {
        val song = item()
        val fresh = original("fresh")
        server.respond = {
            if (it.number == 1)
                Response(
                    original("old", 14_000),
                    tag = tag,
                    modified = modified,
                    ignoreRange = true,
                    cut = 99,
                )
            else Response(fresh, tag = tag, modified = modified, ignoreRange = true)
        }
        downloads.start(song)
        val end =
            downloads.states
                .first { it[song.id]?.status in setOf(DownloadStatus.DONE, DownloadStatus.FAILED) }
                .getValue(song.id)
        assertEquals(DownloadStatus.DONE, end.status)
        onlyFile(fresh)
    }
}
