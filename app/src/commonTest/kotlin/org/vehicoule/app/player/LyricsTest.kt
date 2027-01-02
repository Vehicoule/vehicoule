package org.vehicoule.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Lyrics

class LyricsTest {
    private val times = listOf(1_000L, 4_000L, 4_000L, 9_000L)

    @Test
    fun `the line that is sung is the last one that has started`() {
        assertEquals(-1, times.lastPassed(0))
        assertEquals(0, times.lastPassed(1_000))
        assertEquals(0, times.lastPassed(3_999))
        assertEquals(2, times.lastPassed(4_000))
        assertEquals(3, times.lastPassed(60_000))
        assertEquals(-1, emptyList<Long>().lastPassed(5))
    }

    @Test
    fun `each word ends where it is in the line`() {
        fun line(text: String, vararg words: String) =
            Lyrics.Line(0, text, words.map { Lyrics.Word(0, it) })
        assertEquals(listOf(2, 5, 10), line("la la lala", "la ", "la ", "lala").ends())
        assertEquals(listOf(3, 7), line("one two", "one", " two ").ends())
        // Cut inside a word.
        assertEquals(listOf(2, 6, 10), line("yesterday!", "ye", "ster", "day!").ends())
        // Not the words of this text.
        assertEquals(emptyList(), line("one two", "one", "three").ends())
        assertEquals(emptyList(), line("one two").ends())
    }

    @Test
    fun `one empty line is enough between two verses`() {
        assertEquals(
            listOf("a", "b", "", "c", "", "d"),
            Lyrics.Plain("\n a\nb \n\n  \n\nc\r\n\r\nd\n").verses(),
        )
        assertEquals(emptyList(), Lyrics.Plain(" \n ").verses())
    }
}
