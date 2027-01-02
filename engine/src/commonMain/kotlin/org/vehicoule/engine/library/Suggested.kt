package org.vehicoule.engine.library

import org.vehicoule.api.ItemId
import org.vehicoule.api.Reason
import org.vehicoule.api.Suggestion
import org.vehicoule.api.Suggestions
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items

private const val DAY = 86_400_000L

/** Fewer do not make a mix, or a row. */
private const val MIX = 8
private const val ROW = 3
private const val LINES = 4

/** More are not read. */
private const val MIX_MAX = 50
private const val ROW_MAX = 12

/** A track, or an album with what was done with its tracks. */
internal class Owned(
    val id: String,
    val album: String? = null,
    val person: String? = null,
    val year: Int? = null,
    /** Null: it was only played. */
    val savedMs: Long? = null,
    val liked: Boolean = false,
    val plays: Int = 0,
    /** 0: never. */
    val lastMs: Long = 0,
    /** Nothing can open it now. */
    val gone: Boolean = false,
) {
    val loved
        get() = liked || plays >= 3
}

internal class Chosen(
    val reason: Reason,
    val ids: List<String>,
    val from: String? = null,
    val decade: Int? = null,
)

internal class Choices(val album: Chosen?, val mixes: List<Chosen>, val rows: List<Chosen>)

/** What [Suggestions] shows on the day that began at [dayMs]. The same answer all day long. */
internal fun choose(tracks: List<Owned>, albums: List<Owned>, dayMs: Long): Choices {
    val day = Day(tracks.filter { !it.gone }, albumsOf(tracks, albums), dayMs)
    return Choices(day.album(), day.mixes(), day.rows())
}

/** Those the user keeps, or has tracks of, and can play. They were heard when their tracks were. */
private fun albumsOf(tracks: List<Owned>, albums: List<Owned>): List<Owned> {
    val inside = tracks.groupBy { it.album }
    return albums.mapNotNull { album ->
        val own = inside[album.id].orEmpty()
        if (if (own.isEmpty()) album.savedMs == null else own.all { it.gone })
            return@mapNotNull null
        Owned(
            album.id,
            person = album.person,
            year = album.year,
            savedMs = album.savedMs ?: own.mapNotNull { it.savedMs }.maxOrNull(),
            liked = album.liked,
            plays = own.sumOf { it.plays },
            lastMs = own.maxOfOrNull { it.lastMs } ?: 0,
        )
    }
}

private class Day(val tracks: List<Owned>, val albums: List<Owned>, val dayMs: Long) {
    private val byPerson = tracks.filter { it.person != null }.groupBy { it.person!! }

    /** The most played first, those of the last months before the others. */
    private val people =
        byPerson.entries
            .map { (id, own) ->
                val lately = own.filter { it.lastMs >= dayMs - 90 * DAY }.sumOf { it.plays }
                Triple(id, lately, own.sumOf { it.plays })
            }
            .filter { it.third > 0 }
            .sortedWith(compareBy({ -it.second }, { -it.third }, { it.first }))
            .map { it.first }

    /** The order of the day: an item that comes or goes does not move the others. */
    private fun turn(id: String): Int {
        var h = id.hashCode() xor (dayMs xor (dayMs ushr 32)).toInt()
        h = (h xor (h ushr 16)) * -2048144789
        h = (h xor (h ushr 13)) * -1028477387
        return h xor (h ushr 16)
    }

    private fun List<Owned>.drawn() = sortedWith(compareBy({ turn(it.id) }, { it.id }))

    private fun List<Owned>.ids(most: Int) = take(most).map { it.id }

    private fun row(reason: Reason, from: List<Owned>, least: Int, about: String? = null) =
        if (from.size < least) null else Chosen(reason, from.ids(ROW_MAX), about)

    fun album(): Chosen? {
        fun one(reason: Reason, from: List<Owned>) =
            from.minWithOrNull(compareBy({ turn(it.id) }, { it.id }))?.let {
                Chosen(reason, listOf(it.id))
            }
        return one(
            Reason.FORGOTTEN,
            albums.filter { it.loved && it.plays > 0 && it.lastMs < dayMs - 30 * DAY },
        )
            ?: one(Reason.NEVER_PLAYED, albums.filter { it.plays == 0 })
            ?: one(Reason.OFTEN, albums.filter { it.plays >= 3 })
    }

    fun mixes(): List<Chosen> {
        fun mix(reason: Reason, from: List<Owned>, person: String? = null, decade: Int? = null) =
            if (from.size < MIX) null else Chosen(reason, from.drawn().ids(MIX_MAX), person, decade)

        val kept = tracks.filter { it.savedMs != null }
        val years = albums.associate { it.id to it.year }
        val decades =
            kept
                .groupBy { track -> (track.year ?: years[track.album])?.let { it / 10 * 10 } }
                .filterKeys { it != null }
        val all =
            people
                .take(8)
                .mapNotNull { mix(Reason.PERSON, byPerson.getValue(it), person = it) }
                .sortedBy { turn(it.from!!) }
                .take(3) +
                decades
                    .mapNotNull { (decade, own) -> mix(Reason.DECADE, own, decade = decade) }
                    .sortedBy { turn("${it.decade}") }
                    .take(2) +
                listOfNotNull(
                    mix(Reason.LIKED, tracks.filter { it.liked }),
                    mix(Reason.NEVER_PLAYED, kept.filter { it.plays == 0 }),
                )
        return all.sortedBy { turn("${it.reason} ${it.from} ${it.decade}") }
    }

    fun rows(): List<Chosen> =
        listOfNotNull(
            samePeople(),
            row(Reason.NOW, now(), LINES),
            if (people.size < ROW) null else Chosen(Reason.PEOPLE, people.take(ROW_MAX)),
            row(
                Reason.ADDED,
                albums
                    .filter { it.savedMs != null }
                    .sortedWith(compareBy({ -it.savedMs!! }, { it.id })),
                ROW,
            ),
            row(
                Reason.FORGOTTEN,
                tracks.filter { it.loved && it.plays > 0 && it.lastMs < dayMs - 182 * DAY }.drawn(),
                LINES,
            ),
        )

    private fun samePeople(): Chosen? {
        val theirs = albums.filter { it.person != null }.groupBy { it.person }
        return albums
            .filter { it.lastMs >= dayMs - 30 * DAY && it.person != null }
            .sortedWith(compareBy({ -it.lastMs }, { it.id }))
            .firstNotNullOfOrNull { heard ->
                val others = theirs.getValue(heard.person).filter { it.id != heard.id }
                row(Reason.SAME_PEOPLE, others.drawn(), ROW, heard.id)
            }
    }

    /** One of each person heard these days, then a second one of each... */
    private fun now(): List<Owned> {
        val each =
            byPerson.values
                .filter { own -> own.any { it.lastMs >= dayMs - 30 * DAY } }
                .sortedWith(compareBy({ own -> -own.maxOf { it.lastMs } }, { it.first().id }))
                .take(ROW_MAX)
                .map { own -> own.filter { it.lastMs < dayMs - 7 * DAY }.drawn().take(ROW_MAX) }
        return (0 until ROW_MAX).flatMap { i -> each.mapNotNull { it.getOrNull(i) } }
    }
}

internal fun Tables.readSuggestions(
    universe: Universe,
    dayMs: Long,
    unavailable: Set<ItemId>,
): Suggestions {
    val tracks = ArrayList<Owned>()
    val albums = ArrayList<Owned>()
    libraryQueries
        .suggestable(dayMs, universe.name.lowercase()) {
            id,
            kind,
            album,
            person,
            year,
            saved,
            liked,
            plays,
            last ->
            val one =
                Owned(
                    id,
                    album,
                    person,
                    year?.toInt(),
                    saved,
                    liked != null && liked < dayMs,
                    plays?.toInt() ?: 0,
                    last ?: 0,
                    gone = ItemId(id) in unavailable,
                )
            if (kind == "album") albums += one else tracks += one
        }
        .executeAsList()
    val chosen = choose(tracks, albums, dayMs)
    val all = listOfNotNull(chosen.album) + chosen.mixes + chosen.rows
    val found =
        items(all.flatMap { it.ids + listOfNotNull(it.from) }.map(::ItemId)).associateBy {
            it.id.value
        }
    fun shown(one: Chosen) =
        Suggestion(
            one.reason,
            one.ids.mapNotNull(found::get),
            one.from?.let(found::get),
            one.decade,
        )
    return Suggestions(
        chosen.album?.let(::shown),
        chosen.mixes.map(::shown),
        chosen.rows.map(::shown),
    )
}
