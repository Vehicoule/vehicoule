package org.vehicoule.engine.online

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Parent
import org.vehicoule.engine.Choice
import org.vehicoule.engine.Match.DOUBTFUL
import org.vehicoule.engine.Match.NONE
import org.vehicoule.engine.Match.SURE
import org.vehicoule.engine.choose
import org.vehicoule.engine.compare

class RecordingTest {
    @Test
    fun `a qualifier belongs to its title and a remixer to its mix`() {
        val by = listOf("Mist Vale")
        fun track(title: String) = sampleTrack(title, by)
        assertSymmetricPairs(
            listOf(
                pairCase("self titled", track("Mist Vale (Live)"), track("Live"), NONE),
                pairCase(
                    "live is part of the name",
                    track("Glass Live"),
                    track("Glass (Live)"),
                    NONE,
                ),
                pairCase(
                    "guest and recording",
                    track("Glass (feat. Lune - Live)"),
                    track("Glass"),
                    NONE,
                ),
                pairCase(
                    "reversed credits",
                    track("Glass (Mint Rose Remix)"),
                    track("Glass (Rose Mint Remix)"),
                    NONE,
                ),
                pairCase(
                    "second remix",
                    track("Glass (Fern Remix) [Dusk Remix]"),
                    track("Glass (Dusk Remix) [Fern Remix]"),
                    NONE,
                ),
                pairCase(
                    "different nights",
                    track("Glass (Live)").copy(parent = Parent("Arc Night 2")),
                    track("Glass (Live)").copy(parent = Parent("Arc Night")),
                    DOUBTFUL,
                ),
                pairCase(
                    "same night, whether the album says live or not",
                    track("Glass (Live)").copy(parent = Parent("Arc Night")),
                    track("Glass (Live)").copy(parent = Parent("Arc Night (Live)")),
                    SURE,
                ),
                pairCase(
                    "same album title, other places",
                    track("Glass (Live)").copy(parent = Parent("Arc Night (Live in Rome)")),
                    track("Glass (Live)").copy(parent = Parent("Arc Night (Live in Oslo)")),
                    DOUBTFUL,
                ),
                pairCase(
                    "new master, however it is said",
                    track("Glass (2004 Remastered Version)"),
                    track("Glass"),
                    SURE,
                ),
                pairCase(
                    "version of the album",
                    track("Glass (Explicit Version)"),
                    track("Glass"),
                    SURE,
                ),
                pairCase(
                    "different keys",
                    track("Prelude in C# Minor"),
                    track("Prelude in C Minor"),
                    NONE,
                ),
                pairCase(
                    "missing soloist",
                    sampleTrack("Sonata in G Minor", by + "Lune"),
                    sampleTrack("Sonata in G Minor", by),
                    DOUBTFUL,
                ),
                pairCase(
                    "next volume",
                    sampleBook("Mist Stair").copy(number = 3),
                    sampleBook("Mist Stair").copy(number = 4),
                    NONE,
                ),
                pairCase(
                    "remake",
                    sampleVideo("Mist Stair", 2024),
                    sampleVideo("Mist Stair", 2025),
                    NONE,
                ),
                pairCase(
                    "suffix with a year",
                    track("Pine (Deluxe 2022)"),
                    track("Pine"),
                    DOUBTFUL,
                ),
                pairCase(
                    "duo and member",
                    sampleTrack("Intro", by + "Rill"),
                    track("Intro"),
                    SURE,
                ),
                pairCase("different parts", track("Dusk Pt. 2"), track("Dusk Pt. 3"), NONE),
                pairCase("another script", track("朝星 - Dawn Star"), track("Dawn Star"), DOUBTFUL),
            ),
        )
    }

    @Test
    fun `an explicit version never replaces one that says nothing`() {
        val wanted = sampleTrack("Interlude").copy(explicit = false)
        val unknown = wanted.copy(durationMs = 201_000, explicit = null)
        val explicit = wanted.copy(explicit = true)
        assertEquals(Choice.Sure(unknown), choose(wanted, listOf(explicit, unknown)))
    }

    @Test
    fun `known clean beats unknown even at the end of a large list`() {
        val wanted = sampleTrack("Interlude").copy(explicit = false)
        val candidates =
            List(20_000) { sampleTrack("Interlude").copy(id = org.vehicoule.api.ItemId("id-$it")) }
        val clean = wanted.copy(durationMs = 201_000)
        assertEquals(Choice.Sure(clean), choose(wanted, candidates + clean))
        val hostile = sampleTrack("(".repeat(999) + "x")
        assertEquals(NONE, compare(hostile, wanted))
    }
}
