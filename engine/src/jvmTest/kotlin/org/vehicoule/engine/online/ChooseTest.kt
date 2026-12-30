package org.vehicoule.engine.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Universe
import org.vehicoule.engine.Choice
import org.vehicoule.engine.choose

/** Rules 6 (person uniqueness) and 7: candidate selection and tie-breaking. */
class ChooseTest {
    private fun track(
        id: String,
        title: String = "Harbour Lights",
        creators: List<String> = listOf("Ana Ferreira"),
        durationMs: Long? = 188_000L,
        album: String? = "Low Tide",
        explicit: Boolean? = null,
    ) =
        Item(
            id = ItemId(id),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = title,
            creators = creators.map { Creator(it) },
            durationMs = durationMs,
            parent = album?.let { Parent(it) },
            explicit = explicit,
        )

    private fun person(id: String, name: String) =
        Item(id = ItemId(id), universe = Universe.MUSIC, kind = Kind.PERSON, title = name)

    @Test
    fun `rule 7 - empty or all-NONE candidates return Choice None`() {
        val wanted = track("wanted")
        assertEquals(Choice.None, choose(wanted, emptyList()))
        val noneCandidates =
            listOf(
                track("c1", creators = listOf("Liam Novak")),
                track("c2", title = "Harbour Lights (Live)"),
                track("c3", durationMs = 240_000L),
            )
        assertEquals(Choice.None, choose(wanted, noneCandidates))
    }

    @Test
    fun `rule 7 - single SURE wins over DOUBTFUL and NONE candidates`() {
        val wanted = track("wanted")
        val doubtful = track("doubt", durationMs = 195_000L)
        val none = track("live", title = "Harbour Lights (Live)")
        val sure = track("sure", title = "Harbour Lights (Remastered)", durationMs = 189_000L)

        assertEquals(Choice.Sure(sure), choose(wanted, listOf(none, doubtful, sure)))
    }

    @Test
    fun `rule 7 - doubtful keeps at most 5 candidates, best first, and excludes NONE`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = false)
        val none = track("none", title = "Harbour Lights (Live)", durationMs = 200_000L)
        // All 7 below are DOUBTFUL (4 s to 10 s away from 200 s).
        val d10 = track("d10", durationMs = 210_000L, album = "Other")
        val d9 = track("d9", durationMs = 209_000L, album = "Other")
        val d8 = track("d8", durationMs = 208_000L, album = "Other")
        val d7 = track("d7", durationMs = 207_000L, album = "Other")
        val d6 = track("d6", durationMs = 206_000L, album = "Other")
        val d5 = track("d5", durationMs = 205_000L, album = "Other")
        val best = track("best", durationMs = 204_000L, album = "Low Tide", explicit = false)

        val result =
            assertIs<Choice.Doubtful>(choose(wanted, listOf(d10, none, d9, d8, d7, d6, d5, best)))
        assertTrue(result.items.size in 1..5)
        assertTrue(result.items.all { it in listOf(best, d5, d6, d7, d8, d9, d10) })
        assertEquals(result.items.distinct(), result.items)
        assertTrue(none !in result.items)
        assertEquals(best, result.items.first())
    }

    @Test
    fun `rule 7 - among multiple SURE, explicit flag beats album and length`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = true)
        val wrongExplicit =
            track("clean", durationMs = 200_000L, album = "Low Tide", explicit = false)
        val rightExplicit =
            track("explicit", durationMs = 202_500L, album = "Greatest Cuts", explicit = true)

        assertEquals(
            Choice.Sure(rightExplicit),
            choose(wanted, listOf(wrongExplicit, rightExplicit)),
        )

        val wantedClean =
            wanted.copy(
                explicit = false,
                parent = rightExplicit.parent,
                durationMs = rightExplicit.durationMs,
            )
        assertEquals(
            Choice.Sure(wrongExplicit),
            choose(wantedClean, listOf(rightExplicit, wrongExplicit)),
        )
    }

    @Test
    fun `rule 7 - among multiple SURE with equal explicit, same album beats closer length`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = false)
        val closerWrongAlbum =
            track("other", durationMs = 200_000L, album = "Compilation", explicit = false)
        val sameAlbum = track("same", durationMs = 202_000L, album = "Low Tide", explicit = false)

        assertEquals(Choice.Sure(sameAlbum), choose(wanted, listOf(closerWrongAlbum, sameAlbum)))
    }

    @Test
    fun `rule 7 - among multiple SURE with equal explicit and album, closest length wins`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = false)
        val farther = track("far", durationMs = 197_200L, album = "Low Tide", explicit = false)
        val closer = track("close", durationMs = 200_300L, album = "Low Tide", explicit = false)

        assertEquals(Choice.Sure(closer), choose(wanted, listOf(farther, closer)))
    }

    @Test
    fun `rule 7 - among completely tied SURE candidates, provider order wins`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = false)
        val first = track("first", durationMs = 200_500L, album = "Low Tide", explicit = false)
        val second = track("second", durationMs = 200_500L, album = "Low Tide", explicit = false)

        assertEquals(Choice.Sure(first), choose(wanted, listOf(first, second)))
        assertEquals(Choice.Sure(second), choose(wanted, listOf(second, first)))
    }

    @Test
    fun `rule 7 - tie-breakers never raise DOUBTFUL to SURE or NONE to DOUBTFUL`() {
        val wanted = track("wanted", durationMs = 200_000L, album = "Low Tide", explicit = true)
        val doubtful =
            track(
                id = "d",
                title = "Harbour Lights (Winter Session)",
                durationMs = 200_000L,
                album = "Low Tide",
                explicit = true,
            )
        assertEquals(Choice.Doubtful(listOf(doubtful)), choose(wanted, listOf(doubtful)))

        val none =
            track(
                id = "n",
                title = "Harbour Lights (Live)",
                durationMs = 200_000L,
                album = "Low Tide",
                explicit = true,
            )
        assertEquals(Choice.None, choose(wanted, listOf(none)))
    }

    @Test
    fun `rule 6 - person with same name is SURE only when one candidate has it`() {
        val wanted = person("wanted", "Ana Ferreira")
        val one = person("p1", "Ana Ferreira")
        val two = person("p2", "Ana Ferreira")
        val other = person("p3", "Liam Novak")

        assertEquals(Choice.Sure(one), choose(wanted, listOf(other, one)))
        val ambiguous = assertIs<Choice.Doubtful>(choose(wanted, listOf(one, other, two)))
        assertEquals(setOf(one, two), ambiguous.items.toSet())
        assertEquals(Choice.None, choose(wanted, listOf(other)))
    }
}
