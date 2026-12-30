package org.vehicoule.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe

class MatchTest {
    private val song = song("Lumière", 201_000)

    private fun song(title: String, durationMs: Long?, by: String = "Ana Ferreira") =
        Item(
            ItemId(title),
            Universe.MUSIC,
            Kind.TRACK,
            title,
            creators = listOf(Creator(by)),
            durationMs = durationMs,
        )

    private fun check(expected: Match, a: Item, b: Item) {
        assertEquals(expected, compare(a, b))
        assertEquals(expected, compare(b, a))
    }

    @Test
    fun `sure needs the title, somebody and the length`() {
        check(Match.SURE, song, song("LUMIERE", 202_500, "ana ferreira"))
        check(Match.DOUBTFUL, song, song("Lumiere", 209_000))
        check(Match.DOUBTFUL, song, song("Lumiere", null))
        check(Match.NONE, song, song("Lumiere", 201_000, "Someone Else"))
        check(Match.NONE, song, song("Lumiere (Live)", 201_000))
        check(Match.NONE, song, song.copy(kind = Kind.ALBUM))
    }

    @Test
    fun `a public code is enough`() {
        val one = song.copy(codes = Codes(isrc = "ZZNOR2600001"))
        check(Match.SURE, one, song("帰り道", null).copy(codes = Codes(isrc = "zznor2600001")))
        check(Match.NONE, one, song("帰り道", null).copy(codes = Codes(isrc = "ZZNOR2600002")))
    }
}
