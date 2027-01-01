package org.vehicoule.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Lyrics

class LyricsTest {
    private val lines = listOf(1_000L, 4_000L, 4_000L, 9_000L).map { Lyrics.Line(it, "la") }

    @Test
    fun `the line that is sung is the last one that has started`() {
        assertEquals(-1, lineAt(lines, 0))
        assertEquals(0, lineAt(lines, 1_000))
        assertEquals(0, lineAt(lines, 3_999))
        assertEquals(2, lineAt(lines, 4_000))
        assertEquals(3, lineAt(lines, 60_000))
        assertEquals(-1, lineAt(emptyList(), 5))
    }
}
