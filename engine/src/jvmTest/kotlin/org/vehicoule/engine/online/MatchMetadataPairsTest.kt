package org.vehicoule.engine.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.vehicoule.api.Codes
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe
import org.vehicoule.engine.Match.DOUBTFUL
import org.vehicoule.engine.Match.NONE
import org.vehicoule.engine.Match.SURE
import org.vehicoule.engine.compare

/** Rules 3 to 6: scripts, creators, lengths, and non-track kinds tested symmetrically. */
class MatchMetadataPairsTest {
    private val cases: List<MatchPairCase> =
        listOf(
            pairCase(
                "creator before a repeated work",
                sampleTrack("Zilo — Néa : Ten: Néa [Deluxe]", listOf("Zilo")),
                sampleTrack("Néa Ten Néa", listOf("Zilo")),
                SURE,
            ),
            pairCase(
                "a person name keeps repeated words",
                samplePerson("霞 : Ten: 霞"),
                samplePerson("霞 Ten 霞"),
                SURE,
            ),
            pairCase(
                "case insensitive code with dotless i",
                sampleTrack("Tin", codes = Codes(isrc = "ZI-2")),
                sampleTrack("Rim", codes = Codes(isrc = "zı2")),
                SURE,
            ),
            // Rule 3: scripts preserved; empty fold never matches.
            pairCase(
                "r3 Latin diacritics and case",
                sampleTrack("Café de l'Été", listOf("Élodie Vasseur")),
                sampleTrack("cafe de l'ete", listOf("Elodie Vasseur")),
                SURE,
            ),
            pairCase(
                "r3 Japanese same title",
                sampleTrack("帰り道", listOf("藤井 春"), 176_000),
                sampleTrack("帰り道 (Remastered)", listOf("藤井 春"), 176_000),
                SURE,
            ),
            pairCase(
                "r3 Japanese diff titles same creator and length",
                sampleTrack("帰り道", listOf("藤井 春"), 176_000),
                sampleTrack("夏の雨", listOf("藤井 春"), 176_000),
                NONE,
            ),
            pairCase(
                "r3 Cyrillic same title",
                sampleTrack("Северный ветер", listOf("Иван Морозов"), 190_000),
                sampleTrack("северный ветер", listOf("иван морозов"), 191_000),
                SURE,
            ),
            pairCase(
                "r3 Cyrillic diff titles same length",
                sampleTrack("Северный ветер", listOf("Иван Морозов"), 190_000),
                sampleTrack("Южный берег", listOf("Иван Морозов"), 190_000),
                NONE,
            ),
            pairCase(
                "r3 Arabic diff titles same length",
                sampleTrack("نور الفجر", listOf("ليلى منصور"), 210_000),
                sampleTrack("صوت البحر", listOf("ليلى منصور"), 210_000),
                NONE,
            ),
            pairCase(
                "r3 Greek diacritics fold letters stay",
                sampleTrack("Θάλασσα", listOf("Νίκος Πέτρου"), 185_000),
                sampleTrack("Θαλασσα", listOf("Νικος Πετρου"), 185_000),
                SURE,
            ),
            pairCase(
                "r3 Korean diff titles same length",
                sampleTrack("바다의 노래", listOf("김서연"), 205_000),
                sampleTrack("밤하늘", listOf("김서연"), 205_000),
                NONE,
            ),
            pairCase(
                "r3 empty fold never matches another",
                sampleTrack("\u0301", listOf("Ana Ferreira")),
                sampleTrack("\u0300", listOf("Ana Ferreira")),
                NONE,
            ),
            pairCase(
                "r3 empty fold never matches itself",
                sampleTrack("  ", listOf("Ana Ferreira")),
                sampleTrack("  ", listOf("Ana Ferreira")),
                NONE,
            ),
            // Rule 4: creators.
            pairCase(
                "r4 creators reversed order",
                sampleTrack("Night Ferry", listOf("Ana Ferreira", "Marco Silva")),
                sampleTrack("Night Ferry", listOf("Marco Silva", "Ana Ferreira")),
                SURE,
            ),
            pairCase(
                "r4 collaborators split ampersand",
                sampleTrack("Night Ferry", listOf("Ana Ferreira & Marco Silva")),
                sampleTrack("Night Ferry", listOf("Marco Silva")),
                SURE,
            ),
            pairCase(
                "r4 collaborators split comma and feat",
                sampleTrack("Night Ferry", listOf("Ana Ferreira, Marco Silva feat. Solene Park")),
                sampleTrack("Night Ferry", listOf("Solene Park")),
                SURE,
            ),
            pairCase(
                "r4 collaborators split x and slash",
                sampleTrack("Night Ferry", listOf("Ana Ferreira x Marco Silva")),
                sampleTrack("Night Ferry", listOf("Marco Silva / Nora Chen")),
                SURE,
            ),
            pairCase(
                "r4 trap same title and length two people",
                sampleTrack("Harbour Lights", listOf("Ana Ferreira"), 188_000),
                sampleTrack("Harbour Lights", listOf("Liam Novak"), 188_000),
                NONE,
            ),
            pairCase(
                "r4 unknown creator one side",
                sampleTrack("Harbour Lights", listOf("Ana Ferreira"), 188_000),
                sampleTrack("Harbour Lights", emptyList(), 188_000),
                DOUBTFUL,
            ),
            pairCase(
                "r4 creators unknown on both sides",
                sampleTrack("Night Ferry", emptyList()),
                sampleTrack("Night Ferry", emptyList()),
                DOUBTFUL,
            ),
            pairCase(
                "r4 overlap only in the second creator",
                sampleTrack("Night Ferry", listOf("Marco Silva", "Ana Ferreira")),
                sampleTrack("Night Ferry", listOf("Solene Park", "Ana Ferreira")),
                SURE,
            ),
            pairCase(
                "r4 artist prefix stripped before song title",
                sampleTrack("Ana Ferreira - Night Ferry", listOf("Ana Ferreira")),
                sampleTrack("Night Ferry", listOf("Ana Ferreira")),
                SURE,
            ),
            pairCase(
                "r4 artist prefix stripped before self-titled song",
                sampleTrack("Bad Company - Bad Company", listOf("Bad Company")),
                sampleTrack("Bad Company", listOf("Bad Company")),
                SURE,
            ),
            pairCase(
                "r4 self-titled band dash remaster keeps title",
                sampleTrack("The Band - 2000 Remaster", listOf("The Band")),
                sampleTrack("The Band", listOf("The Band")),
                SURE,
            ),
            pairCase(
                "r4 with arrangement on album is not surely the plain album",
                sampleAlbum("Low Tide (With Strings)", listOf("Ana Ferreira"), 5),
                sampleAlbum("Low Tide", listOf("Ana Ferreira"), 5),
                DOUBTFUL,
            ),
            // Rule 5: durations.
            pairCase(
                "r5 lengths exactly 3 s apart",
                sampleTrack("Quiet Pier", ms = 200_000),
                sampleTrack("Quiet Pier", ms = 203_000),
                SURE,
            ),
            pairCase(
                "r5 lengths 3.001 s apart",
                sampleTrack("Quiet Pier", ms = 200_000),
                sampleTrack("Quiet Pier", ms = 203_001),
                DOUBTFUL,
            ),
            pairCase(
                "r5 lengths exactly 10 s apart",
                sampleTrack("Quiet Pier", ms = 200_000),
                sampleTrack("Quiet Pier", ms = 210_000),
                DOUBTFUL,
            ),
            pairCase(
                "r5 lengths 10.001 s apart",
                sampleTrack("Quiet Pier", ms = 200_000),
                sampleTrack("Quiet Pier", ms = 210_001),
                NONE,
            ),
            pairCase(
                "r5 unknown length one side",
                sampleTrack("Quiet Pier", ms = 200_000),
                sampleTrack("Quiet Pier", ms = null),
                DOUBTFUL,
            ),
            pairCase(
                "r5 unknown length both sides",
                sampleTrack("Quiet Pier", ms = null),
                sampleTrack("Quiet Pier", ms = null),
                DOUBTFUL,
            ),
            // Rule 6: non-track kinds.
            pairCase(
                "r6 album same title creator and count",
                sampleAlbum("Low Tide", count = 5),
                sampleAlbum("Low Tide (Deluxe)", count = 5),
                SURE,
            ),
            pairCase(
                "r6 album with different count",
                sampleAlbum("Low Tide", count = 5),
                sampleAlbum("Low Tide", count = 12),
                DOUBTFUL,
            ),
            pairCase(
                "r6 album with different title",
                sampleAlbum("Low Tide"),
                sampleAlbum("Dry Pier"),
                NONE,
            ),
            pairCase(
                "r6 film with different title",
                sampleVideo("Northern Fog"),
                sampleVideo("Silver Pier"),
                NONE,
            ),
            pairCase(
                "r6 series with different year",
                sampleVideo("Mica Fog", 2001, kind = Kind.SERIES),
                sampleVideo("Mica Fog", 2002, kind = Kind.SERIES),
                NONE,
            ),
            pairCase(
                "r6 book with different title",
                sampleBook("Dry Pier"),
                sampleBook("Mica Fog"),
                NONE,
            ),
            pairCase(
                "r6 season with different parent",
                samplePart(Universe.VIDEO, Kind.SEASON, "Season 1", "Silver Pier", number = 1),
                samplePart(Universe.VIDEO, Kind.SEASON, "Season 1", "Mica Fog", number = 1),
                NONE,
            ),
            pairCase(
                "r6 episode with different parent",
                samplePart(Universe.VIDEO, Kind.EPISODE, "Dawn", "Silver Pier", 1, 4),
                samplePart(Universe.VIDEO, Kind.EPISODE, "Dawn", "Mica Fog", 1, 4),
                NONE,
            ),
            pairCase(
                "r6 episode with different number",
                samplePart(Universe.VIDEO, Kind.EPISODE, "Dawn", "Silver Pier", 1, 4),
                samplePart(Universe.VIDEO, Kind.EPISODE, "Dawn", "Silver Pier", 1, 5),
                NONE,
            ),
            pairCase(
                "r6 chapter with different number",
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Dawn", "Silver Pier", number = 1),
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Dawn", "Silver Pier", number = 2),
                NONE,
            ),
            pairCase(
                "r6 album different creator is NONE",
                sampleAlbum("Low Tide", listOf("Ana Ferreira"), 5),
                sampleAlbum("Low Tide", listOf("Liam Novak"), 5),
                NONE,
            ),
            pairCase(
                "r6 film same title and year",
                sampleVideo("Northern Fog", 1998, null),
                sampleVideo("northern fog", 1998, null),
                SURE,
            ),
            pairCase(
                "r6 film different year is NONE",
                sampleVideo("Northern Fog", 1998),
                sampleVideo("Northern Fog", 2022),
                NONE,
            ),
            pairCase(
                "r6 series same title and year",
                sampleVideo("Dix minutes d'arrêt", 2021, kind = Kind.SERIES),
                sampleVideo("Dix minutes d'arret", 2021, kind = Kind.SERIES),
                SURE,
            ),
            pairCase(
                "r6 book same title and author",
                sampleBook("Notes from a Smaller Sea"),
                sampleBook("notes from a smaller sea"),
                SURE,
            ),
            pairCase(
                "r6 book different author is NONE",
                sampleBook("Notes from a Smaller Sea", listOf("Olof Lind")),
                sampleBook("Notes from a Smaller Sea", listOf("Clara Holm")),
                NONE,
            ),
            pairCase(
                "r6 book unknown author is DOUBTFUL",
                sampleBook("Notes from a Smaller Sea"),
                sampleBook("Notes from a Smaller Sea", emptyList()),
                DOUBTFUL,
            ),
            pairCase(
                "r6 season same parent and number",
                samplePart(
                    Universe.VIDEO,
                    Kind.SEASON,
                    "Season 2",
                    "Dix minutes d'arrêt",
                    number = 2,
                ),
                samplePart(
                    Universe.VIDEO,
                    Kind.SEASON,
                    "Saison 2",
                    "Dix minutes d'arret",
                    number = 2,
                ),
                SURE,
            ),
            pairCase(
                "r6 season different number is NONE",
                samplePart(
                    Universe.VIDEO,
                    Kind.SEASON,
                    "Season 1",
                    "Dix minutes d'arrêt",
                    number = 1,
                ),
                samplePart(
                    Universe.VIDEO,
                    Kind.SEASON,
                    "Season 2",
                    "Dix minutes d'arrêt",
                    number = 2,
                ),
                NONE,
            ),
            pairCase(
                "r6 episode same parent season and number",
                samplePart(
                    Universe.VIDEO,
                    Kind.EPISODE,
                    "Dawn",
                    "Dix minutes d'arrêt",
                    group = 1,
                    number = 4,
                ),
                samplePart(
                    Universe.VIDEO,
                    Kind.EPISODE,
                    "Aube",
                    "Dix minutes d'arret",
                    group = 1,
                    number = 4,
                ),
                SURE,
            ),
            pairCase(
                "r6 episode different season is NONE",
                samplePart(
                    Universe.VIDEO,
                    Kind.EPISODE,
                    "Dawn",
                    "Dix minutes d'arrêt",
                    group = 1,
                    number = 4,
                ),
                samplePart(
                    Universe.VIDEO,
                    Kind.EPISODE,
                    "Dawn",
                    "Dix minutes d'arrêt",
                    group = 2,
                    number = 4,
                ),
                NONE,
            ),
            pairCase(
                "r6 chapter same parent and number",
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Ch. 12", "雨の図書館", number = 12),
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Chapter 12", "雨の図書館", number = 12),
                SURE,
            ),
            pairCase(
                "r6 chapter different parent is NONE",
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Chapter 12", "雨の図書館", number = 12),
                samplePart(Universe.BOOKS, Kind.CHAPTER, "Chapter 12", "冬の図書館", number = 12),
                NONE,
            ),
            pairCase(
                "r6 person different name is NONE",
                samplePerson("Ana Ferreira"),
                samplePerson("Liam Novak"),
                NONE,
            ),
        )

    @Test
    fun `rules 3 to 6 - scripts, creators, lengths, and non-track kinds hold symmetrically`() {
        assertSymmetricPairs(cases)
    }

    @Test
    fun `rule 6 - a missing year or track count cannot establish a sure match`() {
        for ((a, b) in
            listOf(
                sampleAlbum("Low Tide", count = 5) to sampleAlbum("Low Tide", count = null),
                sampleVideo("Northern Fog", 1998) to sampleVideo("Northern Fog", null),
            )) {
            val forward = compare(a, b)
            assertNotEquals(SURE, forward)
            assertEquals(forward, compare(b, a))
        }
    }
}
