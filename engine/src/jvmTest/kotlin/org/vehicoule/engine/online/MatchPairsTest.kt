package org.vehicoule.engine.online

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Universe
import org.vehicoule.engine.Match
import org.vehicoule.engine.Match.DOUBTFUL
import org.vehicoule.engine.Match.NONE
import org.vehicoule.engine.Match.SURE
import org.vehicoule.engine.compare
import org.vehicoule.engine.sharing.candidateKeys

internal data class MatchPairCase(val label: String, val a: Item, val b: Item, val expected: Match)

internal fun pairCase(label: String, a: Item, b: Item, expected: Match) =
    MatchPairCase(label, a.copy(id = ItemId("left")), b.copy(id = ItemId("right")), expected)

internal fun assertSymmetricPairs(cases: List<MatchPairCase>) {
    val failures = mutableListOf<String>()
    for (item in cases) {
        val forward = compare(item.a, item.b)
        val reverse = compare(item.b, item.a)
        if (forward == Match.SURE && candidateKeys(item.a).none { it in candidateKeys(item.b) }) {
            failures += "${item.label}: sure, but without a key in common"
        }
        if (forward != item.expected) {
            failures += "${item.label} (a,b): expected ${item.expected}, got $forward"
        }
        if (reverse != item.expected) {
            failures += "${item.label} (b,a): expected ${item.expected}, got $reverse"
        }
    }
    assertEquals(emptyList(), failures, failures.joinToString("\n"))
}

internal fun sampleTrack(
    title: String,
    by: List<String> = listOf("Ana Ferreira"),
    ms: Long? = 200_000L,
    codes: Codes = Codes(),
    universe: Universe = Universe.MUSIC,
) =
    Item(
        ItemId(title),
        universe,
        Kind.TRACK,
        title,
        creators = by.map(::Creator),
        durationMs = ms,
        codes = codes,
    )

internal fun sampleAlbum(
    title: String,
    by: List<String> = listOf("Ana Ferreira"),
    count: Int? = 10,
    codes: Codes = Codes(),
) =
    Item(
        ItemId("a:$title"),
        Universe.MUSIC,
        Kind.ALBUM,
        title,
        creators = by.map(::Creator),
        count = count,
        codes = codes,
    )

internal fun sampleVideo(
    title: String,
    year: Int? = 2012,
    ms: Long? = 6_000_000L,
    codes: Codes = Codes(),
    kind: Kind = Kind.FILM,
) =
    Item(
        ItemId("v:$kind:$title:$year"),
        Universe.VIDEO,
        kind,
        title,
        durationMs = ms,
        year = year,
        codes = codes,
    )

internal fun sampleBook(
    title: String,
    by: List<String> = listOf("Olof Lind"),
    codes: Codes = Codes(),
) =
    Item(
        ItemId("b:$title"),
        Universe.BOOKS,
        Kind.BOOK,
        title,
        creators = by.map(::Creator),
        codes = codes,
    )

internal fun samplePart(
    u: Universe,
    k: Kind,
    title: String,
    parent: String,
    group: Int? = null,
    number: Int? = null,
) =
    Item(
        ItemId("p:$k:$parent:$group:$number"),
        u,
        k,
        title,
        parent = Parent(parent),
        group = group,
        number = number,
    )

internal fun samplePerson(name: String, codes: Codes = Codes()) =
    Item(ItemId("per:$name"), Universe.MUSIC, Kind.PERSON, name, codes = codes)

/** Rules 1 to 3: kinds, public codes, version qualifiers, scripts, and title traps. */
class MatchPairsTest {
    private val cases: List<MatchPairCase> =
        listOf(
            // Rule 1: universe, kind, public codes.
            pairCase(
                "r1 diff universe even same code",
                sampleTrack("Harbour", codes = Codes(isrc = "ZZTST001")),
                sampleTrack("Harbour", codes = Codes(isrc = "ZZTST001"), universe = Universe.VIDEO),
                NONE,
            ),
            pairCase(
                "r1 diff kind track vs album",
                sampleTrack("Low Tide"),
                sampleAlbum("Low Tide", count = null),
                NONE,
            ),
            pairCase(
                "r1 diff kind film vs series",
                sampleVideo(
                    "Northern Fog",
                    2019,
                    codes = Codes(imdb = "tt00000002"),
                    kind = Kind.FILM,
                ),
                sampleVideo(
                    "Northern Fog",
                    2019,
                    codes = Codes(imdb = "tt00000002"),
                    kind = Kind.SERIES,
                ),
                NONE,
            ),
            pairCase(
                "r1 same ISRC with missing length",
                sampleTrack("Lumière", ms = 201_000, codes = Codes(isrc = "ZZNOR2600001")),
                sampleTrack(
                    "帰り道",
                    listOf("Other"),
                    ms = null,
                    codes = Codes(isrc = "ZZNOR2600001"),
                ),
                SURE,
            ),
            pairCase(
                "r1 same ISRC 9.999 s apart is SURE",
                sampleTrack("A", ms = 200_000, codes = Codes(isrc = "ZZTST010")),
                sampleTrack("B", listOf("Other"), ms = 209_999, codes = Codes(isrc = "ZZTST010")),
                SURE,
            ),
            pairCase(
                "r1 same ISRC exactly 10 s apart is DOUBTFUL",
                sampleTrack("A", ms = 200_000, codes = Codes(isrc = "ZZTST011")),
                sampleTrack("A", ms = 210_000, codes = Codes(isrc = "ZZTST011")),
                DOUBTFUL,
            ),
            pairCase(
                "r1 same ISRC 40 s apart is DOUBTFUL",
                sampleTrack("Harbour", ms = 188_000, codes = Codes(isrc = "ZZTST012")),
                sampleTrack("Harbour", ms = 228_000, codes = Codes(isrc = "ZZTST012")),
                DOUBTFUL,
            ),
            pairCase(
                "r1 diff ISRCs prove nothing",
                sampleTrack("Harbour Lights", ms = 188_000, codes = Codes(isrc = "ZZTST021")),
                sampleTrack("Harbour Lights", ms = 188_500, codes = Codes(isrc = "ZZTST022")),
                SURE,
            ),
            pairCase(
                "r1 same ISBN on books",
                sampleBook("Notes from a Smaller Sea", codes = Codes(isbn = "9780000000002")),
                sampleBook("Smaller Sea", emptyList(), Codes(isbn = "9780000000002")),
                SURE,
            ),
            pairCase(
                "r1 same IMDB on films",
                sampleVideo("The Lighthouse Keeper", 1998, 6_420_000, Codes(imdb = "tt00000001")),
                sampleVideo("Le Gardien", 1998, 6_425_000, Codes(imdb = "tt00000001")),
                SURE,
            ),
            pairCase(
                "r1 same UPC on albums",
                sampleAlbum("Low Tide", count = 5, codes = Codes(upc = "0000000000123")),
                sampleAlbum("Low Tide Deluxe", count = null, codes = Codes(upc = "0000000000123")),
                SURE,
            ),
            pairCase(
                "r1 same TMDB on series",
                sampleVideo("Dix minutes", 2021, null, Codes(tmdb = "tv-99"), Kind.SERIES),
                sampleVideo("Ten Minutes", 2021, null, Codes(tmdb = "tv-99"), Kind.SERIES),
                SURE,
            ),
            pairCase(
                "r1 same musicbrainz on person",
                samplePerson("Ana Ferreira", Codes(musicbrainz = "mb-0001")),
                samplePerson("A. Ferreira", Codes(musicbrainz = "mb-0001")),
                SURE,
            ),
            pairCase(
                "r1 different codes do not rescue different recordings",
                sampleTrack("Mica Steps", codes = Codes(isrc = "ZZTST2600001")),
                sampleTrack("Mica Steps (Live)", codes = Codes(isrc = "ZZTST2600002")),
                NONE,
            ),
            // Rule 2: guests and neutral qualifiers.
            pairCase(
                "r2 guest feat. joins creators",
                sampleTrack("Salt Air (feat. Marco Silva)", listOf("Ana Ferreira")),
                sampleTrack("Salt Air", listOf("Marco Silva")),
                SURE,
            ),
            pairCase(
                "r2 guest ft. supplies overlap",
                sampleTrack("Salt Air [ft. Marco Silva]", listOf("Ana Ferreira")),
                sampleTrack("Salt Air", listOf("Marco Silva")),
                SURE,
            ),
            pairCase(
                "r2 guest with joins creators",
                sampleTrack("Salt Air (with Marco Silva)", listOf("Ana Ferreira")),
                sampleTrack("Salt Air", listOf("Marco Silva")),
                SURE,
            ),
            pairCase(
                "r2 remaster no year",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Remaster)"),
                SURE,
            ),
            pairCase(
                "r2 remastered with year",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights - 2019 Remastered"),
                SURE,
            ),
            pairCase(
                "r2 deluxe ignored",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights [Deluxe]"),
                SURE,
            ),
            pairCase(
                "r2 explicit and clean ignored",
                sampleTrack("Harbour Lights (Explicit)"),
                sampleTrack("Harbour Lights (Clean)"),
                SURE,
            ),
            pairCase(
                "r2 album and single version ignored",
                sampleTrack("Harbour Lights (Album Version)"),
                sampleTrack("Harbour Lights - Single Version"),
                SURE,
            ),
            pairCase(
                "r2 original mix ignored",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Original Mix)"),
                SURE,
            ),
            pairCase(
                "r2 official audio and video ignored",
                sampleTrack("Harbour Lights [Official Audio]"),
                sampleTrack("Harbour Lights (Official Video)"),
                SURE,
            ),
            pairCase(
                "r2 from film tag ignored",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (From \"The Pale Lantern\")"),
                SURE,
            ),
            // Rule 2: recording-changing words on one side -> NONE (same-length traps).
            pairCase(
                "r2 live on one side same length",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Live)"),
                NONE,
            ),
            pairCase(
                "r2 live at venue on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights - Live at Pier Nine"),
                NONE,
            ),
            pairCase(
                "r2 live on both sides matches",
                sampleTrack("Harbour Lights (Live)", ms = 243_000),
                sampleTrack("Harbour Lights - Live", ms = 244_000),
                SURE,
            ),
            pairCase(
                "r2 remix on one side same length",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Remix)"),
                NONE,
            ),
            pairCase(
                "r2 different remixers same length",
                sampleTrack("Harbour Lights (Nora Chen Remix)"),
                sampleTrack("Harbour Lights (Taro Sato Remix)"),
                NONE,
            ),
            pairCase(
                "r2 same remixer both sides",
                sampleTrack("Harbour Lights (Nora Chen Remix)", ms = 200_000),
                sampleTrack("Harbour Lights - Nora Chen Remix", ms = 201_000),
                SURE,
            ),
            pairCase(
                "r2 acoustic on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Acoustic)"),
                NONE,
            ),
            pairCase(
                "r2 instrumental on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Instrumental)"),
                NONE,
            ),
            pairCase(
                "r2 karaoke on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights - Karaoke Version"),
                NONE,
            ),
            pairCase(
                "r2 cover on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Cover)"),
                NONE,
            ),
            pairCase(
                "r2 tribute on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Tribute)"),
                NONE,
            ),
            pairCase(
                "r2 demo on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Demo)"),
                NONE,
            ),
            pairCase(
                "r2 sped up on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Sped Up)"),
                NONE,
            ),
            pairCase(
                "r2 slowed on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Slowed)"),
                NONE,
            ),
            pairCase(
                "r2 edit on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Radio Edit)"),
                NONE,
            ),
            pairCase(
                "r2 extended on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Extended Mix)"),
                NONE,
            ),
            pairCase(
                "r2 re-recorded on one side",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Re-Recorded)"),
                NONE,
            ),
            pairCase(
                "r2 live vs acoustic is NONE",
                sampleTrack("Harbour Lights (Live)"),
                sampleTrack("Harbour Lights (Acoustic)"),
                NONE,
            ),
            pairCase(
                "r2 an extra recording qualifier matters even after a neutral one",
                sampleTrack("Harbour Lights (Deluxe)"),
                sampleTrack("Harbour Lights (Deluxe) [Acoustic]"),
                NONE,
            ),
            pairCase(
                "r2 a substring inside an unknown qualifier is not live or demo",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Alive Demolition)"),
                DOUBTFUL,
            ),
            pairCase(
                "r2 an extra unknown qualifier still matters with a shared live version",
                sampleTrack("Harbour Lights (Live)"),
                sampleTrack("Harbour Lights (Live) [Winter Session]"),
                DOUBTFUL,
            ),
            // Rule 2: unknown qualifier -> DOUBTFUL; whole-word traps.
            pairCase(
                "r2 unknown bracket qualifier",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights (Winter Session)"),
                DOUBTFUL,
            ),
            pairCase(
                "r2 unknown dash suffix",
                sampleTrack("Harbour Lights"),
                sampleTrack("Harbour Lights - Part II"),
                DOUBTFUL,
            ),
            pairCase(
                "r2 trap Alive is not live",
                sampleTrack("Alive"),
                sampleTrack("Alive (2022 Remaster)"),
                SURE,
            ),
            pairCase(
                "r2 trap Alive vs Alive (Live)",
                sampleTrack("Alive"),
                sampleTrack("Alive (Live)"),
                NONE,
            ),
            pairCase(
                "r2 trap Live Forever is not live",
                sampleTrack("Live Forever"),
                sampleTrack("Live Forever [Official Audio]"),
                SURE,
            ),
            pairCase(
                "r2 trap Live Forever vs Forever",
                sampleTrack("Live Forever"),
                sampleTrack("Forever"),
                NONE,
            ),
            pairCase(
                "r2 trap Live Forever vs Live Forever (Live)",
                sampleTrack("Live Forever"),
                sampleTrack("Live Forever (Live)"),
                NONE,
            ),
            pairCase(
                "r2 trap Deliverance Demolition whole word",
                sampleTrack("Deliverance of Demolition"),
                sampleTrack("Deliverance of Demolition (Deluxe)"),
                SURE,
            ),
            pairCase(
                "r2 trap Credit Discovery whole word",
                sampleTrack("Credit Discovery"),
                sampleTrack("Credit Discovery (Single Version)"),
                SURE,
            ),
            pairCase(
                "r2 trap Dancing With Myself keeps with",
                sampleTrack("Dancing With Myself"),
                sampleTrack("Dancing With Myself (Live)"),
                NONE,
            ),
            pairCase(
                "r2 trap With or Without You keeps with",
                sampleTrack("With or Without You"),
                sampleTrack("With or Without You (Remastered)"),
                SURE,
            ),
        )

    @Test
    fun `rules 1 and 2 - codes, versions, and title traps hold symmetrically`() {
        assertSymmetricPairs(cases)
    }
}
