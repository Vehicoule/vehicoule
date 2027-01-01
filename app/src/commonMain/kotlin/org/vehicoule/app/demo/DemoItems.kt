package org.vehicoule.app.demo

import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Universe

/** Made-up works, chosen to be awkward: long names, other scripts, missing details. */
internal object DemoItems {
    private val COVERS =
        listOf("berry", "sunday", "neo", "red", "night", "yates", "zero", "blue", "snail", "aydio")

    private val people =
        listOf(
            "Ana Ferreira",
            "Les Marées",
            "The Quiet Engine",
            "藤井 春",
            "ياسمين",
            "Olof & the Very Long Winter Orchestra",
        )

    val albums =
        listOf(
                "Low Tide",
                "Ce qu'il reste de l'été",
                "春の庭",
                "An Album Whose Name Does Not Fit on One Line at All",
                "Nightwalker, Vol. 1",
                "Blueberry Hill",
                "Élan",
                "Zero Hour",
                "Small Hours",
                "Quai des brumes",
                "On Sundays I Dream",
            )
            .mapIndexed { i, title ->
                Item(
                    ItemId("album-$i"),
                    Universe.MUSIC,
                    Kind.ALBUM,
                    title,
                    creators = by(i),
                    year = 2010 + i,
                    count = 6,
                    cover = Cover(COVERS[i % COVERS.size]),
                )
            }

    val tracks = albums.flatMapIndexed { a, album ->
        List(6) { i ->
            Item(
                id = ItemId("track-$a-$i"),
                universe = Universe.MUSIC,
                kind = Kind.TRACK,
                title =
                    listOf(
                        "Lumière",
                        "Harbour Lights",
                        "帰り道",
                        "Interlude",
                        "Où tu vas",
                        "Last Train, First Snow",
                    )[i],
                creators = if (i == 3) emptyList() else by(a),
                durationMs = 95_000L + 31_000 * i,
                codes = Codes(isrc = "ZZDEM26${a}000$i"),
                parent = Parent(album.title, album.id),
                cover = album.cover,
                number = i + 1,
            )
        }
    }

    private val video =
        listOf(
            Item(
                ItemId("film-0"),
                Universe.VIDEO,
                Kind.FILM,
                "The Lighthouse Keeper's Son",
                creators = by(0),
                durationMs = 6_420_000,
                year = 1998,
            ),
            Item(
                ItemId("series-0"),
                Universe.VIDEO,
                Kind.SERIES,
                "Dix minutes d'arrêt",
                creators = by(1),
                year = 2021,
                count = 2,
            ),
            Item(
                ItemId("series-1"),
                Universe.VIDEO,
                Kind.SERIES,
                "星をひろう",
                Section.ANIME,
                by(3),
                year = 2019,
                count = 1,
            ),
        )

    private val books =
        listOf(
            Item(
                ItemId("book-0"),
                Universe.BOOKS,
                Kind.BOOK,
                "Notes from a Smaller Sea",
                creators = by(0),
                year = 1932,
            ),
            Item(
                ItemId("book-1"),
                Universe.BOOKS,
                Kind.BOOK,
                "Le Chat de l'horloger",
                Section.COMIC,
                by(1),
                count = 3,
            ),
            Item(
                ItemId("book-2"),
                Universe.BOOKS,
                Kind.BOOK,
                "雨の図書館",
                Section.MANGA,
                by(3),
                count = 12,
            ),
        )

    val all = albums + tracks + video + books

    private val persons = people.mapIndexed { i, name ->
        Item(
            ItemId("person-$i"),
            Universe.MUSIC,
            Kind.PERSON,
            name,
            cover = Cover(COVERS[(i + 4) % COVERS.size]),
        )
    }

    private val known = (all + persons).associateBy { it.id }

    /** Any of them, people included. */
    fun find(id: ItemId) = known[id]

    private fun by(i: Int) =
        listOf(Creator(people[i % people.size], ItemId("person-${i % people.size}")))
}
