package org.vehicoule.engine

import kotlin.math.abs
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.engine.online.Title
import org.vehicoule.engine.online.coveredBy
import org.vehicoule.engine.online.names
import org.vehicoule.engine.online.plain
import org.vehicoule.engine.online.words

/** From the best to the worst: of several answers, the greatest is the one to follow. */
internal enum class Match {
    SURE,
    /** Never played or merged: the user is asked. */
    DOUBTFUL,
    NONE,
}

private const val SameLengthMs = 3_000L
private const val OtherLengthMs = 10_000L
private const val MaxChoices = 5

/**
 * Whether two descriptions speak of the same thing. The only judge, for search results, for another
 * provider, for a local file and for a backup. The order of the two does not matter.
 */
internal fun compare(a: Item, b: Item): Match = compare(Described(a), Described(b))

/** An item with its words taken apart once: it may be compared with hundreds of others. */
internal class Described(val item: Item) {
    val title by lazy { Title(item.title, item.creators) }
    val personName = if (item.kind == Kind.PERSON) words(plain(item.title)) else emptyList()
    val album by lazy { item.parent?.let { Title(it.title) } }
    val people by lazy {
        item.creators.flatMapTo(title.guests.toMutableSet()) { names(plain(it.name)) }
    }

    /**
     * Those who play. Somebody named in the title or by the album, "Composer: Work", wrote it: two
     * pianists who share a composer did not make the same recording.
     */
    val players by lazy {
        if (item.creators.size < 2) people
        else
            item.creators
                .map { plain(it.name) }
                .filter { name ->
                    val last = words(name).lastOrNull().orEmpty()
                    val isAuthor = last in title.words || last in album?.words.orEmpty()
                    !isAuthor || last.length <= 2
                }
                .flatMapTo(mutableSetOf(), ::names)
                .ifEmpty { people } + title.guests
    }

    /** An opus number or a key: the composer is then among the creators, and not always named. */
    val isWork by lazy { workMarks.containsMatchIn(title.core) }

    private companion object {
        val workMarks =
            Regex(
                "\\b(op|bwv|kv?|rv|hwv|hob|woo) \\d|\\b[a-g]( flat| sharp)? (major|minor)\\b",
            )
    }
}

internal fun compare(a: Described, b: Described): Match {
    val x = a.item
    val y = b.item
    if (x.universe != y.universe || x.kind != y.kind) return Match.NONE
    if (haveSameCode(x, y)) {
        val gap = gap(x, y)
        return if (gap != null && gap >= OtherLengthMs) Match.DOUBTFUL else Match.SURE
    }
    return when (x.kind) {
        Kind.TRACK -> {
            val duration = length(gap(x, y))
            if (duration == Match.NONE) return Match.NONE
            val title = titles(a.title, b.title)
            if (title == Match.NONE) return Match.NONE
            val first = maxOf(duration, title, people(a, b))
            if (first == Match.SURE) performance(a, b) else first
        }
        Kind.ALBUM,
        Kind.PLAYLIST -> {
            val count = if (same(x.count, y.count) == Match.SURE) Match.SURE else Match.DOUBTFUL
            maxOf(count, titles(a.title, b.title), people(a, b))
        }
        Kind.FILM,
        Kind.SERIES -> maxOf(same(x.year, y.year), titles(a.title, b.title))
        // Volumes often share a title and an author.
        Kind.BOOK -> maxOf(ifKnown(x.number, y.number), titles(a.title, b.title), people(a, b))
        Kind.SEASON,
        Kind.EPISODE,
        Kind.CHAPTER -> parts(a, b)
        Kind.PERSON -> {
            val name = a.personName
            if (name.isNotEmpty() && name == b.personName) Match.SURE else Match.NONE
        }
    }
}

/** What [choose] decided among the candidates a plugin returned. */
internal sealed interface Choice {
    data class Sure(val item: Item) : Choice

    data class Doubtful(val items: List<Item>) : Choice

    data object None : Choice
}

/** Picks the best match for [wanted] among [candidates], breaking ties among SURE ones only. */
internal fun choose(wanted: Item, candidates: List<Item>): Choice {
    val one = Described(wanted)
    val written = wanted.parent?.title?.let(::plain)
    val order =
        compareBy<Described>(
            { explicitGap(wanted, it.item) },
            { written != null && it.item.parent?.title?.let(::plain) != written },
            { wanted.parent != null && it.album?.core != one.album?.core },
            { gap(wanted, it.item) ?: Long.MAX_VALUE },
        )
    // Keep at most five, in provider order on a tie. A name alone must be unique.
    val best = mutableListOf<Described>()
    var grade = Match.NONE
    var coded: Item? = null
    var ambiguous = false
    for (item in candidates) {
        val next = Described(item)
        val match = compare(one, next)
        if (match == Match.NONE || match > grade) continue
        if (match < grade) {
            grade = match
            best.clear()
        }
        if (wanted.kind == Kind.PERSON && match == Match.SURE && haveSameCode(wanted, item)) {
            if (coded == null) coded = item else ambiguous = true
        }
        val limit = if (match == Match.SURE && wanted.kind != Kind.PERSON) 1 else MaxChoices
        val at = best.indexOfFirst { order.compare(next, it) < 0 }
        if (at >= 0) best.add(at, next) else if (best.size < limit) best.add(next)
        if (best.size > limit) best.removeAt(limit)
    }
    if (best.isEmpty()) return Choice.None
    if (grade == Match.SURE) {
        if (wanted.kind != Kind.PERSON || best.size == 1) return Choice.Sure(best.first().item)
        if (coded != null && !ambiguous) return Choice.Sure(coded)
    }
    return Choice.Doubtful(best.map { it.item })
}

/** Most plugins only say it of the explicit ones: unknown is closer to clean. */
private fun explicitGap(a: Item, b: Item) =
    when {
        a.explicit == b.explicit -> 0
        (a.explicit == true) != (b.explicit == true) -> 2
        else -> 1
    }

private fun titles(x: Title, y: Title): Match =
    when {
        x.core.isEmpty() || y.core.isEmpty() -> Match.NONE
        x.versions != y.versions -> Match.NONE
        // One title in two scripts, "幸 - Sachi", when the other only has one of them.
        x.core != y.core ->
            if (isOtherName(x.core, y) || isOtherName(y.core, x)) Match.DOUBTFUL else Match.NONE
        x.remixers != y.remixers ->
            if (x.remixers.isEmpty() || y.remixers.isEmpty()) Match.DOUBTFUL else Match.NONE
        x.others != y.others -> Match.DOUBTFUL
        else -> Match.SURE
    }

private fun isOtherName(core: String, title: Title) =
    core in title.others && isLatin(core) != isLatin(title.core)

private fun isLatin(text: String) = text.none { it.isLetter() && it > '\u024f' }

private fun people(a: Described, b: Described): Match =
    when {
        a.people.isEmpty() || b.people.isEmpty() -> Match.DOUBTFUL
        a.people.none { it in b.people } -> Match.NONE
        a.title.withGuests.any { !coveredBy(it, b.people) } ||
            b.title.withGuests.any { !coveredBy(it, a.people) } -> Match.DOUBTFUL
        else -> Match.SURE
    }

/** The same song by the same name can still be another recording. This only ever lowers a match. */
private fun performance(a: Described, b: Described): Match {
    val x = a.title
    val y = b.title
    val isOther =
        a.players.none { it in b.players } ||
            (a.isWork || b.isWork) && a.players != b.players ||
            x.guests.isNotEmpty() && y.guests.isNotEmpty() && x.guests.none { it in y.guests } ||
            // "(Remix)" does not say whose: every creator and guest must agree.
            "remix" in x.versions && x.remixers.isEmpty() && !samePeople(a, b) ||
            // "(Live)" does not say where, but its album does.
            "live" in x.versions && x.others.isEmpty() && areOtherNights(a.album, b.album)
    return if (isOther) Match.DOUBTFUL else Match.SURE
}

private fun samePeople(a: Described, b: Described): Boolean =
    a.item.creators.all { coveredBy(plain(it.name), b.people) } &&
        b.item.creators.all { coveredBy(plain(it.name), a.people) } &&
        a.title.guestParts.all { coveredBy(it, b.people) } &&
        b.title.guestParts.all { coveredBy(it, a.people) }

/** Whether the album says "(Live)" as well changes nothing. */
private fun areOtherNights(a: Title?, b: Title?) =
    a != null && b != null && (a.core != b.core || a.others != b.others)

/** A season, an episode or a chapter: its place says more than its title. */
private fun parts(a: Described, b: Described): Match {
    val x = a.item
    val y = b.item
    val numbers = maxOf(same(x.number, y.number), ifKnown(x.group, y.group))
    val first = a.album
    val second = b.album
    if (first == null || second == null)
        return maxOf(Match.DOUBTFUL, numbers, titles(a.title, b.title))
    return maxOf(
        numbers,
        if ((x.group == null) == (y.group == null)) Match.SURE else Match.DOUBTFUL,
        titles(first, second),
    )
}

private fun same(a: Int?, b: Int?): Match =
    if (a == null || b == null) Match.DOUBTFUL else ifKnown(a, b)

private fun ifKnown(a: Int?, b: Int?): Match =
    if (a == null || b == null || a == b) Match.SURE else Match.NONE

private fun gap(a: Item, b: Item): Long? {
    val first = a.durationMs ?: return null
    return b.durationMs?.let { abs(first - it) }
}

private fun length(gap: Long?): Match =
    when {
        gap == null -> Match.DOUBTFUL
        gap <= SameLengthMs -> Match.SURE
        gap <= OtherLengthMs -> Match.DOUBTFUL
        else -> Match.NONE
    }

private fun haveSameCode(a: Item, b: Item): Boolean {
    // An episode may carry the code of its series, a track the one of its album.
    if (ifKnown(a.number, b.number) == Match.NONE && a.kind in partKinds) return false
    if (ifKnown(a.group, b.group) == Match.NONE && a.kind in partKinds) return false
    val x = a.codes
    val y = b.codes
    return (a.kind == Kind.TRACK && equalCode(x.isrc, y.isrc)) ||
        (a.kind == Kind.ALBUM && equalCode(x.upc, y.upc)) ||
        (a.kind == Kind.BOOK && equalCode(x.isbn, y.isbn)) ||
        equalCode(x.imdb, y.imdb) ||
        equalCode(x.tmdb, y.tmdb) ||
        equalCode(x.musicbrainz, y.musicbrainz)
}

private fun equalCode(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    val code = a.filter(Char::isLetterOrDigit)
    return code.isNotEmpty() && code.equals(b.filter(Char::isLetterOrDigit), ignoreCase = true)
}

/** Told by their place in another item, more than by their own title. */
internal val partKinds = setOf(Kind.SEASON, Kind.EPISODE, Kind.CHAPTER)
