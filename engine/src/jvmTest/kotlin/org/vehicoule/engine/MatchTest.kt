package org.vehicoule.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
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

    private fun by(title: String, vararg people: String, album: String? = null) =
        song(title, 201_000)
            .copy(
                creators = people.map { Creator(it) },
                parent = album?.let { Parent(it, ItemId(it)) },
            )

    @Test
    fun `two who play the same work did not make the same recording`() {
        val title = "Marlow: Suite No. 2, Op. 14: III. Rondo"
        val one = by(title, "Edda Marlow", "Ana Ferreira")
        check(Match.SURE, one, by(title, "Ana Ferreira", "Edda Marlow"))
        check(Match.DOUBTFUL, one, by(title, "Edda Marlow", "Jon Tellier"))
        // The composer alone does not say who plays.
        val sonata = by("Sonata in C Major", "Edda Marlow", "Ana Ferreira")
        check(Match.DOUBTFUL, sonata, by("Sonata in C Major", "Edda Marlow", "Jon Tellier"))
        // Some repeat the work before its movement.
        val long = "Suite No. 2, Op. 14 : Marlow: Suite No. 2, Op. 14: III. Rondo"
        check(Match.SURE, one, by(long, "Edda Marlow", "Ana Ferreira"))
    }

    @Test
    fun `a vague version is only sure with what says which one`() {
        val remix = by("Paper Boats (Remix) [feat. Jon Tellier]", "Ana Ferreira")
        check(Match.SURE, remix, by("Paper Boats (feat. Jon Tellier) - Remix", "Ana Ferreira"))
        check(Match.DOUBTFUL, remix, by("Paper Boats (Remix) [feat. Lou Varga]", "Ana Ferreira"))
        check(Match.DOUBTFUL, remix, by("Paper Boats (Remix)", "Ana Ferreira"))
        val live = by("Paper Boats (Live)", "Ana Ferreira", album = "One Night in Orsk")
        check(Match.SURE, live, live.copy(id = ItemId("other")))
        check(Match.SURE, live, by("Paper Boats - Live", "Ana Ferreira"))
        check(Match.DOUBTFUL, live, by(live.title, "Ana Ferreira", album = "The Harbour Tapes"))
    }

    @Test
    fun `a name or a title may be written in several ways`() {
        val one = by("Paper Boats", "The Low Lanterns")
        check(Match.SURE, one, by("Paper Boats", "Low Lanterns"))
        check(Match.SURE, one, by("The Low Lanterns - Paper Boats", "Low Lanterns"))
        check(Match.SURE, one, by("Paper Boats \uD83C\uDF0A", "The Low Lanterns"))
        // One script or the other is maybe the same song, never surely.
        val both = by("\u7D19\u306E\u821F - Paper Boats", "The Low Lanterns")
        check(Match.DOUBTFUL, both, one)
        // The marks of an accent go, those that make another letter stay.
        check(Match.NONE, by("\u304B\u304D", "Ana"), by("\u304B\u304E", "Ana"))
    }

    @Test
    fun `a code only speaks of its own kind`() {
        val song = by("Paper Boats", "Ana Ferreira")
        val codes = Codes(upc = "0000000000017")
        val other = by("Glass Hours", "Ana Ferreira")
        check(Match.NONE, song.copy(codes = codes), other.copy(codes = codes))
        val book = song.copy(kind = Kind.BOOK, durationMs = null)
        check(Match.SURE, book.copy(number = 1), book)
        check(Match.NONE, book.copy(number = 1), book.copy(number = 2))
    }

    @Test
    fun `the album itself comes first, then its other editions, then the closest length`() {
        val wanted = by("Paper Boats", "Ana Ferreira", album = "Glass Hours")
        val deluxe = by("Paper Boats", "Ana Ferreira", album = "Glass Hours (Deluxe Edition)")
        val other = by("Paper Boats", "Ana Ferreira", album = "Best of Summer")
        val longer = wanted.copy(durationMs = 203_000)
        assertEquals(Choice.Sure(longer), choose(wanted, listOf(other, deluxe, longer)))
        assertEquals(Choice.Sure(deluxe), choose(wanted, listOf(other, deluxe)))
        val longerDeluxe = deluxe.copy(durationMs = 203_000)
        assertEquals(Choice.Sure(deluxe), choose(wanted, listOf(longerDeluxe, deluxe)))
    }
}
