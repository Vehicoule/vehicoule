package org.vehicoule.android

import androidx.media3.common.C
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.vehicoule.engine.Http
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

class HttpRangeReaderTest {
    private val ranges = mutableListOf<String>()

    private fun reader(vararg parts: String): HttpRangeReader {
        val http =
            object : Http {
                override suspend fun send(request: Request): Reply {
                    val part = parts[ranges.size]
                    ranges += request.headers.getValue("Range")
                    return object : Reply {
                        override val status = if (part.startsWith("*")) 416 else 206
                        override val headers =
                            if (part == "*") emptyMap() else mapOf("Content-Range" to "bytes $part")
                        private var sent = false

                        override suspend fun read(): ByteArray? {
                            if (sent) return null
                            sent = true
                            val start = part.substringBefore('-').toInt()
                            return byteArrayOf(start.toByte(), (start + 1).toByte())
                        }

                        override fun close() {}
                    }
                }
            }
        return HttpRangeReader(http, "https://example.test/a", emptyMap())
    }

    @Test
    fun unknownTotalContinuesUntilConfirmedEnd() {
        val reader = reader("2-3/*", "4-5/*", "*/6")
        assertEquals(-1L, reader.open(2, -1))
        val data = ByteArray(4)
        assertEquals(2, reader.read(data, 0, 4))
        assertEquals(2, reader.read(data, 2, 2))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(data, 0, 4))
        assertContentEquals(byteArrayOf(2, 3, 4, 5), data)
        assertEquals(listOf("bytes=2-", "bytes=4-", "bytes=6-"), ranges)
        reader.close()
    }

    @Test
    fun aRefusalWithoutASizeAfterTheLastPartIsTheEnd() {
        val reader = reader("2-3/*", "*")
        assertEquals(-1L, reader.open(2, -1))
        assertEquals(2, reader.read(ByteArray(2), 0, 2))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(ByteArray(2), 0, 2))
        reader.close()
    }

    @Test
    fun unknownTotalRespectsTheRequestedEnd() {
        val reader = reader("2-3/*", "4-5/*")
        assertEquals(3L, reader.open(2, 3))
        val data = ByteArray(3)
        assertEquals(2, reader.read(data, 0, 3))
        assertEquals(1, reader.read(data, 2, 1))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(data, 0, 3))
        assertEquals(listOf("bytes=2-4", "bytes=4-4"), ranges)
        reader.close()
    }

    @Test
    fun aKnownTotalSurvivesAWildcardSegment() {
        val reader = reader("2-3/*", "4-5/8", "6-7/*")
        assertEquals(-1L, reader.open(2, -1))
        val data = ByteArray(6)
        for (i in 0..4 step 2) assertEquals(2, reader.read(data, i, 2))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(data, 0, 6))
        assertContentEquals(byteArrayOf(2, 3, 4, 5, 6, 7), data)
        reader.close()
    }

    @Test
    fun anEarlyEndCannotOverrideAKnownTotal() {
        val reader = reader("2-3/8", "*/4")
        assertEquals(6L, reader.open(2, -1))
        assertEquals(2, reader.read(ByteArray(2), 0, 2))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(2), 0, 2) }
        reader.close()
    }

    @Test
    fun laterRangesCannotChangeTheTotalEvenOnABoundedRead() {
        val reader = reader("2-3/8", "4-5/9")
        assertEquals(3L, reader.open(2, 3))
        assertEquals(2, reader.read(ByteArray(3), 0, 3))
        assertFailsWith<InvalidRangeException> { reader.read(ByteArray(3), 0, 3) }
        reader.close()
    }
}
