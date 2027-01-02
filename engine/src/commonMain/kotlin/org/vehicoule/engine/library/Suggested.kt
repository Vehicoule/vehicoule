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

/** Of the persons played most, those a mix may be around. */
private const val PEOPLE_MAX = 20

/** An older one is a mistake in a file. */
private val Years = 1900..2100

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
    /** Of these, those of the last three months. */
    val lately: Int = 0,
    /** 0: never. */
    val lastMs: Long = 0,
    /** Nothing can open it now. */
    val gone: Boolean = false,
    /** When the user first had something of it. */
    val sinceMs: Long? = savedMs,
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

/**
 * What [Suggestions] shows on the day that began at [dayMs]. The same answer all day long: what
 * comes into the library waits for the next one, except among what was added last. The very first
 * day, all of it came today.
 */
internal fun choose(tracks: List<Owned>, albums: List<Owned>, dayMs: Long): Choices {
    val here = tracks.filter { !it.gone }
    val all = albumsOf(tracks, albums)
    val first = (here + all).none { it.plays > 0 || it.sinceMs != null && it.sinceMs < dayMs }
    val untilMs = if (first) dayMs + DAY else dayMs
    fun List<Owned>.before() = filter {
        it.plays > 0 || it.sinceMs != null && it.sinceMs < untilMs
    }
    val day = Day(here.before(), all.before(), all, dayMs, untilMs)
    return Choices(day.album, day.mixes(), day.rows())
}

/** Those the user keeps, or has tracks of, and can play. They were heard when their tracks were. */
private fun albumsOf(tracks: List<Owned>, albums: List<Owned>): List<Owned> {
    val inside = tracks.groupBy { it.album }
    return albums.mapNotNull { album ->
        val own = inside[album.id].orEmpty()
        if ((album.savedMs == null || album.gone) && own.all { it.gone }) return@mapNotNull null
        val saved = own.mapNotNull { it.savedMs }
        Owned(
            album.id,
            person = album.person,
            year = album.year,
            savedMs = album.savedMs ?: saved.maxOrNull(),
            liked = album.liked,
            plays = own.sumOf { it.plays },
            lastMs = own.maxOfOrNull { it.lastMs } ?: 0,
            sinceMs = (saved + listOfNotNull(album.savedMs)).minOrNull(),
        )
    }
}

private class Day(
    val tracks: List<Owned>,
    val albums: List<Owned>,
    /** With those of today. */
    val allAlbums: List<Owned>,
    val dayMs: Long,
    /** What was kept later waits. */
    val untilMs: Long,
) {
    private val byPerson = tracks.filter { it.person != null }.groupBy { it.person!! }

    /** The most played first, those of the last months before the others. */
    private val people =
        byPerson.entries
            .map { (id, own) -> Triple(id, own.sumOf { it.lately }, own.sumOf { it.plays }) }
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

    private fun row(
        reason: Reason,
        from: List<Owned>,
        least: Int,
        most: Int,
        about: String? = null,
    ) = if (from.size < least) null else Chosen(reason, from.ids(most), about)

    /** Covers. The album above is not among them, unless there would be too few. */
    private fun covers(reason: Reason, from: List<Owned>, about: String? = null): Chosen? {
        val others = from.filter { it.id != album?.ids?.single() }
        return row(reason, others.takeIf { it.size >= ROW } ?: from, ROW, ROW_MAX, about)
    }

    /** What to hear again one day, what to discover another. Else one they play, else any. */
    val album: Chosen? = run {
        fun one(reason: Reason, from: List<Owned>) =
            from.minWithOrNull(compareBy({ turn(it.id) }, { it.id }))?.let {
                Chosen(reason, listOf(it.id))
            }
        listOfNotNull(
                one(
                    Reason.FORGOTTEN,
                    albums.filter { it.loved && it.plays > 0 && it.lastMs < dayMs - 30 * DAY },
                ),
                one(Reason.NEVER_PLAYED, albums.filter { it.plays == 0 }),
            )
            .minByOrNull { turn(it.reason.name) }
            ?: one(Reason.OFTEN, albums.filter { it.plays >= 3 })
            ?: one(Reason.KEPT, albums)
    }

    fun mixes(): List<Chosen> {
        fun mix(reason: Reason, from: List<Owned>, person: String? = null, decade: Int? = null) =
            if (from.size < MIX) null else Chosen(reason, from.drawn().ids(MIX_MAX), person, decade)

        val kept = tracks.filter { it.savedMs != null && it.savedMs < untilMs }
        val years = albums.associate { it.id to it.year }
        val decades =
            kept
                .groupBy { track ->
                    (track.year ?: years[track.album])?.takeIf { it in Years }?.let { it / 10 * 10 }
                }
                .filterKeys { it != null }
        val all =
            people
                .take(PEOPLE_MAX)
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
        // One card alone does not make a carousel.
        if (all.size < 2) return emptyList()
        return all.sortedBy { turn("${it.reason} ${it.from} ${it.decade}") }
    }

    /** In this order, except that two neighbours look different as long as it is possible. */
    fun rows(): List<Chosen> {
        val left =
            listOfNotNull(
                    samePeople(),
                    row(Reason.NOW, now(), LINES, MIX_MAX),
                    covers(
                        Reason.ADDED,
                        allAlbums
                            .filter { it.savedMs != null }
                            .sortedWith(compareBy({ -it.savedMs!! }, { it.id })),
                    ),
                    if (people.size < ROW) null else Chosen(Reason.PEOPLE, people.take(ROW_MAX)),
                    row(
                        Reason.FORGOTTEN,
                        tracks
                            .filter {
                                it.loved && it.plays > 0 && it.lastMs < dayMs - 182 * DAY
                            }
                            .drawn(),
                        LINES,
                        MIX_MAX,
                    ),
                )
                .toMutableList()
        return buildList {
            while (left.isNotEmpty()) {
                // One look for more than half of them: it has to come now.
                val most = left.groupBy { it.look }.values.maxBy { it.size }
                val from = if (most.size * 2 > left.size) most else left
                val next = from.find { it.look != lastOrNull()?.look } ?: left.first()
                left -= next
                add(next)
            }
        }
    }

    /** Lines, round pictures or covers. */
    private val Chosen.look
        get() =
            when (reason) {
                Reason.NOW,
                Reason.FORGOTTEN -> 0
                Reason.PEOPLE -> 1
                else -> 2
            }

    private fun samePeople(): Chosen? {
        val theirs = albums.filter { it.person != null }.groupBy { it.person }
        return albums
            .filter { it.lastMs >= dayMs - 30 * DAY && it.person != null }
            .sortedWith(compareBy({ -it.lastMs }, { it.id }))
            .firstNotNullOfOrNull { heard ->
                val others = theirs.getValue(heard.person).filter { it.id != heard.id }
                covers(Reason.SAME_PEOPLE, others.drawn(), heard.id)
            }
    }

    /** One of each person heard these days, then a second one of each... */
    private fun now(): List<Owned> {
        val each =
            byPerson.values
                .filter { own -> own.any { it.lastMs >= dayMs - 30 * DAY } }
                .sortedWith(compareBy({ own -> -own.maxOf { it.lastMs } }, { it.first().id }))
                .map { own -> own.filter { it.lastMs < dayMs - 7 * DAY } }
                .filter { it.isNotEmpty() }
                .take(ROW_MAX)
                .map { it.drawn().take(ROW_MAX) }
        return (0 until ROW_MAX).flatMap { i -> each.mapNotNull { it.getOrNull(i) } }
    }
}

internal fun Tables.readSuggestions(
    universe: Universe,
    dayMs: Long,
    openers: Set<String>,
    /** Those that can say what is in an album. */
    describers: Set<String>,
): Suggestions {
    // Read with the rest: a file that goes is never shown for a moment.
    val unavailable = readUnavailable(openers)
    val tracks = ArrayList<Owned>()
    val albums = ArrayList<Owned>()
    libraryQueries
        .suggestable(describers, dayMs - 90 * DAY, dayMs, universe.name.lowercase()) {
            id,
            kind,
            album,
            person,
            year,
            saved,
            liked,
            plays,
            lately,
            last,
            opens ->
            val one =
                Owned(
                    id,
                    album,
                    person,
                    year?.toInt(),
                    saved,
                    liked != null && liked < dayMs,
                    plays?.toInt() ?: 0,
                    lately?.toInt() ?: 0,
                    last ?: 0,
                    gone = if (kind == "album") !opens else ItemId(id) in unavailable,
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
