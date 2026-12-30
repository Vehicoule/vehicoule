package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

/** Some servers send a long answer at the speed of playback, and pieces at full speed. */
class LongFileTest {
    private val piece = 10 * 1024 * 1024
    private val size = 2 * piece + 19

    @Test
    fun `a size learned on resume counts beyond the first piece`() = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        server.assets = { listOf(Asset(it, bytes = size.takeIf { server.calls.isNotEmpty() })) }
        server.respond = {
            if (it.number == 1) Response(bytes, ignoreRange = true, announceLength = false, cut = 7)
            else Response(bytes, chunk = 1 shl 20)
        }
        downloads.start(song)
        assertEquals(size.toLong(), done(song.id).bytes)
        onlyFile(bytes)
    }

    @Test fun `a 200 with a short length cannot shrink the same file`() = shortReply(true)

    @Test fun `a 200 without length cannot shrink the same file`() = shortReply(false)

    private fun shortReply(length: Boolean) = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        server.respond = {
            when (it.number) {
                1 -> Response(bytes, cut = 7)
                3 -> Response(bytes.copyOf(99), ignoreRange = true, announceLength = length)
                else -> Response(bytes, chunk = 1 shl 20)
            }
        }
        downloads.start(song)
        assertEquals(size.toLong(), done(song.id).bytes)
        onlyFile(bytes)
    }

    @Test fun `a 416 between pieces starts over`() = restartAfter { it.copy(error = 416) }

    @Test
    fun `a range extending beyond the piece starts over`() = restartAfter {
        it.copy(announceLength = false, contentRange = "bytes $piece-${size - 1}/$size")
    }

    @Test
    fun `a changed weak tag between pieces starts over`() =
        restartAfter("W/$TAG") {
            it.copy(body = original("other", size), tag = "W/\"second\"")
        }

    private fun restartAfter(tag: String = TAG, second: (Response) -> Response) = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        val reply = Response(bytes, tag = tag, chunk = 1 shl 20)
        server.assets = { listOf(Asset(it, bytes = size)) }
        server.respond = { if (it.number == 2) second(reply) else reply }
        downloads.start(song)
        done(song.id)
        assertEquals(0, server.calls[2].offset)
        onlyFile(bytes)
    }

    @Test
    fun `a long file comes in pieces, and a cut resumes inside one`() = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        val cut = piece + 4321
        server.assets = { listOf(Asset(it, bytes = size)) }
        server.respond = {
            Response(bytes, cut = if (it.number == 2) cut else null, chunk = 1 shl 20)
        }
        downloads.start(song)
        assertEquals(size.toLong(), done(song.id).bytes)
        onlyFile(bytes)
        assertEquals(
            listOf(
                "bytes=0-${piece - 1}",
                "bytes=$piece-${2 * piece - 1}",
                "bytes=$cut-",
            ),
            server.calls.map { it.range },
        )
        assertEquals(listOf(null, TAG, TAG), server.calls.map { it.validator })
    }

    @Test
    fun `a file changed between two pieces is taken again whole`() = downloadsTest {
        val song = item()
        val old = original(song.title, size)
        val new = original("replacement", size)
        server.assets = { listOf(Asset(it, bytes = size)) }
        server.respond = {
            if (it.number == 1) Response(old, chunk = 1 shl 20)
            else Response(new, tag = "\"second\"", chunk = 1 shl 20)
        }
        downloads.start(song)
        done(song.id)
        onlyFile(new)
    }

    @Test
    fun `a server that ignores the end of a piece still gives a whole file`() = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        server.assets = { listOf(Asset(it, bytes = size)) }
        server.respond = { Response(bytes, ignoreRange = true, chunk = 1 shl 20) }
        downloads.start(song)
        done(song.id)
        onlyFile(bytes)
        assertEquals(1, server.calls.size)
    }

    @Test
    fun `a piece that stops short is never taken for the end`() = downloadsTest {
        val song = item()
        val bytes = original(song.title, size)
        server.assets = { listOf(Asset(it, bytes = size)) }
        server.respond = {
            val whole = if (it.number == 2) bytes.copyOf(piece + 99) else bytes
            Response(whole, total = size, chunk = 1 shl 20)
        }
        downloads.start(song)
        done(song.id)
        onlyFile(bytes)
    }
}
