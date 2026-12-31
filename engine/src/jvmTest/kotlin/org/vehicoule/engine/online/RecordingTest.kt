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
    fun `feat and with clauses do not swallow recording qualifiers or arrangements`() {
        val beatles = listOf("The Beatles")
        assertSymmetricPairs(
            listOf(
                pairCase(
                    "feat followed by remix",
                    sampleTrack("Midnight (feat. Zara Remix)"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "feat followed by comma live",
                    sampleTrack("Midnight (feat. Zara, Live)"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "feat followed by comma live matches live with guest",
                    sampleTrack("Midnight (feat. Zara, Live)"),
                    sampleTrack("Midnight (Live)", listOf("Ana Ferreira", "Zara")),
                    SURE,
                ),
                pairCase(
                    "feat followed by comma remix matches remix with guest",
                    sampleTrack("Midnight (feat. Zara, Remix)"),
                    sampleTrack("Midnight (Remix) [feat. Zara]"),
                    SURE,
                ),
                pairCase(
                    "feat followed by nested bracket live",
                    sampleTrack("Midnight (feat. Zara [Live])"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "with followed by comma live",
                    sampleTrack("Midnight (with Zara, Live)"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "with followed by comma live matches live with collaborator",
                    sampleTrack("Midnight (with Zara, Live)"),
                    sampleTrack("Midnight (Live)", listOf("Ana Ferreira", "Zara")),
                    SURE,
                ),
                pairCase(
                    "bare feat followed by acoustic",
                    sampleTrack("Midnight feat. Zara Acoustic"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "feat followed by slowed and reverb",
                    sampleTrack("Midnight (feat. Zara, Slowed + Reverb)"),
                    sampleTrack("Midnight"),
                    NONE,
                ),
                pairCase(
                    "with arrangement is not surely the studio track",
                    sampleTrack("Yesterday (With Strings)", beatles),
                    sampleTrack("Yesterday", beatles),
                    DOUBTFUL,
                ),
                pairCase(
                    "same with arrangement on both sides",
                    sampleTrack("Yesterday (With Strings)", beatles),
                    sampleTrack("Yesterday (With Strings) [2009 Remaster]", beatles),
                    SURE,
                ),
                pairCase(
                    "with collaborator confirmed in creators",
                    sampleTrack("Salt Air (with Marco Silva)"),
                    sampleTrack("Salt Air", listOf("Ana Ferreira", "Marco Silva")),
                    SURE,
                ),
                pairCase(
                    "with collaborator confirmed in feat",
                    sampleTrack("Salt Air (with Marco Silva)"),
                    sampleTrack("Salt Air (feat. Marco Silva)"),
                    SURE,
                ),
                pairCase(
                    "with collaborator absent from other side asks instead of assuming",
                    sampleTrack("Salt Air (with Marco Silva)"),
                    sampleTrack("Salt Air"),
                    DOUBTFUL,
                ),
                pairCase(
                    "with multiple collaborators all present",
                    sampleTrack("Salt Air (with Marco Silva & Nora Chen)"),
                    sampleTrack("Salt Air", listOf("Ana Ferreira", "Marco Silva", "Nora Chen")),
                    SURE,
                ),
                pairCase(
                    "with part of title not stripped",
                    sampleTrack("Dancing With Myself", listOf("Billy Idol")),
                    sampleTrack("Dancing With Myself (2001 Remaster)", listOf("Billy Idol")),
                    SURE,
                ),
                pairCase(
                    "artist prefix before title starting with With",
                    sampleTrack("U2 - With or Without You", listOf("U2")),
                    sampleTrack("With or Without You", listOf("U2")),
                    SURE,
                ),
            ),
        )
    }

    @Test
    fun `unnamed remix requires all creators and guests to agree`() {
        assertSymmetricPairs(
            listOf(
                pairCase(
                    "different remixers in creators",
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd", "Rosalía")),
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd", "Major Lazer")),
                    DOUBTFUL,
                ),
                pairCase(
                    "remixer in combined creator vs solo",
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd & Major Lazer")),
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd")),
                    DOUBTFUL,
                ),
                pairCase(
                    "remixer in creators matches remixer in feat",
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd", "Rosalía")),
                    sampleTrack("Blinding Lights (Remix) (feat. Rosalía)", listOf("The Weeknd")),
                    SURE,
                ),
                pairCase(
                    "combined creator matches separate creators on remix",
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd & Rosalía")),
                    sampleTrack("Blinding Lights (Remix)", listOf("The Weeknd", "Rosalía")),
                    SURE,
                ),
            ),
        )
    }

    @Test
    fun `self-titled songs and artist names with qualifier words keep their meaning`() {
        val sabbath = listOf("Black Sabbath")
        val live = listOf("Live")
        val crew = listOf("The Remix Crew")
        assertSymmetricPairs(
            listOf(
                pairCase(
                    "self-titled dash remaster",
                    sampleTrack("Black Sabbath - 2009 Remaster", sabbath),
                    sampleTrack("Black Sabbath", sabbath),
                    SURE,
                ),
                pairCase(
                    "self-titled dash live vs paren live",
                    sampleTrack("Black Sabbath - Live", sabbath),
                    sampleTrack("Black Sabbath (Live)", sabbath),
                    SURE,
                ),
                pairCase(
                    "self-titled dash live is not song titled Live",
                    sampleTrack("Black Sabbath - Live", sabbath),
                    sampleTrack("Live", sabbath),
                    NONE,
                ),
                pairCase(
                    "self-titled dash radio edit vs paren radio edit",
                    sampleTrack("Black Sabbath - Radio Edit", sabbath),
                    sampleTrack("Black Sabbath (Radio Edit)", sabbath),
                    SURE,
                ),
                pairCase(
                    "self-titled dash live at venue",
                    sampleTrack("Black Sabbath - Live at Leeds", sabbath),
                    sampleTrack("Black Sabbath (Live at Leeds)", sabbath),
                    SURE,
                ),
                pairCase(
                    "artist prefix before self-titled song and remaster",
                    sampleTrack("Black Sabbath - Black Sabbath - 2009 Remaster", sabbath),
                    sampleTrack("Black Sabbath", sabbath),
                    SURE,
                ),
                pairCase(
                    "numeric self-titled dash deluxe",
                    sampleTrack("1989 - Deluxe", listOf("1989")),
                    sampleTrack("1989", listOf("1989")),
                    SURE,
                ),
                pairCase(
                    "artist called Live as prefix",
                    sampleTrack("Live - Lightning Crashes", live),
                    sampleTrack("Lightning Crashes", live),
                    SURE,
                ),
                pairCase(
                    "artist called Live self-titled dash live is not studio",
                    sampleTrack("Live - Live", live),
                    sampleTrack("Live", live),
                    NONE,
                ),
                pairCase(
                    "artist called Live as guest",
                    sampleTrack("Harbour Lights (feat. Live)"),
                    sampleTrack("Harbour Lights", listOf("Ana Ferreira", "Live")),
                    SURE,
                ),
                pairCase(
                    "artist called Live as guest is not live version",
                    sampleTrack("Harbour Lights (feat. Live)"),
                    sampleTrack("Harbour Lights (Live)"),
                    NONE,
                ),
                pairCase(
                    "artist called Live after ampersand as guest",
                    sampleTrack("Harbour Lights (feat. Zara & Live)"),
                    sampleTrack("Harbour Lights", listOf("Ana Ferreira", "Zara", "Live")),
                    SURE,
                ),
                pairCase(
                    "artist called The Remix Crew as prefix",
                    sampleTrack("The Remix Crew - Harbour Lights", crew),
                    sampleTrack("Harbour Lights", crew),
                    SURE,
                ),
                pairCase(
                    "artist called The Remix Crew self-titled with prefix",
                    sampleTrack("The Remix Crew - The Remix Crew", crew),
                    sampleTrack("The Remix Crew", crew),
                    SURE,
                ),
                pairCase(
                    "artist called The Remix Crew self-titled dash remaster",
                    sampleTrack("The Remix Crew - 2020 Remaster", crew),
                    sampleTrack("The Remix Crew", crew),
                    SURE,
                ),
                pairCase(
                    "artist called The Remix Crew as guest",
                    sampleTrack("Harbour Lights (feat. The Remix Crew)"),
                    sampleTrack("Harbour Lights", listOf("Ana Ferreira", "The Remix Crew")),
                    SURE,
                ),
                pairCase(
                    "artist prefix before title starting with Live",
                    sampleTrack("Oasis - Live Forever", listOf("Oasis")),
                    sampleTrack("Live Forever", listOf("Oasis")),
                    SURE,
                ),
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
