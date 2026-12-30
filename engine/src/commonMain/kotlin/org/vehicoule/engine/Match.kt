package org.vehicoule.engine

import kotlin.math.abs
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.engine.online.Title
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
    private val creators = item.creators.map { plain(it.name) }
    private val named by lazy { creators.flatMapTo(mutableSetOf(), ::names) }
    val title by lazy { Title(item.title, named) }
    val album by lazy { item.parent?.let { Title(it.title) } }

    /** Everybody, the guests of the title included. */
    val people by lazy { named + title.guests }

    /**
     * Those who play. Somebody named in the title or by the album, "Composer: Work", wrote it: two
     * pianists who share a composer did not make the same recording.
     */
    val players by lazy {
        creators
            .filterIndexed { i, name ->
                val last = words(name).lastOrNull().orEmpty()
                val isAuthor = last in title.words || i > 0 && last in album?.words.orEmpty()
                !isAuthor || last.length <= 2
            }
            .flatMapTo(mutableSetOf(), ::names)
            .ifEmpty { named } + title.guests
    }

    /** An opus number or a key: the composer is then among the creators, and not always named. */
    val isWork by lazy { workMarks.containsMatchIn(title.words.joinToString(" ")) }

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
            val first = maxOf(length(gap(x, y)), titles(a, b))
            if (first == Match.NONE) first else maxOf(first, people(a, b), performance(a, b))
        }
        Kind.ALBUM,
        Kind.PLAYLIST -> {
            val count = if (same(x.count, y.count) == Match.SURE) Match.SURE else Match.DOUBTFUL
            maxOf(count, titles(a, b), people(a, b))
        }
        Kind.FILM,
        Kind.SERIES -> maxOf(same(x.year, y.year), titles(a, b))
        // Volumes often share a title and an author.
        Kind.BOOK -> maxOf(ifKnown(x.number, y.number), titles(a, b), people(a, b))
        Kind.SEASON,
        Kind.EPISODE,
        Kind.CHAPTER -> parts(a, b)
        Kind.PERSON -> {
            val name = words(plain(x.title))
            if (name.isNotEmpty() && name == words(plain(y.title))) Match.SURE else Match.NONE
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
    val album = one.album?.core
    val written = wanted.parent?.let { plain(it.title) }
    val judged = candidates.map { Described(it) }.groupBy { compare(one, it) }
    fun best(match: Match) =
        judged[match]
            .orEmpty()
            .sortedWith(
                compareBy(
                    { (it.item.explicit == true) != (wanted.explicit == true) },
                    // The album itself before its other editions.
                    { written == null || it.item.parent?.let { on -> plain(on.title) } != written },
                    { album == null || it.album?.core != album },
                    { gap(wanted, it.item) ?: Long.MAX_VALUE },
                ),
            )
            .map { it.item }
    val sure = best(Match.SURE)
    // Two people may have the same name: only a code tells them apart.
    val isAmbiguous = wanted.kind == Kind.PERSON && sure.size > 1
    val chosen =
        if (isAmbiguous) sure.singleOrNull { haveSameCode(wanted, it) } else sure.firstOrNull()
    if (chosen != null) return Choice.Sure(chosen)
    val doubtful = (sure + best(Match.DOUBTFUL)).take(MaxChoices)
    return if (doubtful.isEmpty()) Choice.None else Choice.Doubtful(doubtful)
}

private fun titles(a: Described, b: Described): Match {
    val x = a.title
    val y = b.title
    return when {
        x.core.isEmpty() || y.core.isEmpty() -> Match.NONE
        x.words == y.words -> Match.SURE
        // One title in two scripts, "幸 - Sachi", when the other only has one of them.
        x.core != y.core ->
            if (isOtherName(x.core, y) || isOtherName(y.core, x)) Match.DOUBTFUL else Match.NONE
        x.versions != y.versions -> Match.NONE
        x.remixers != y.remixers ->
            if (x.remixers.containsAll(y.remixers) || y.remixers.containsAll(x.remixers))
                Match.DOUBTFUL
            else Match.NONE
        x.others != y.others -> Match.DOUBTFUL
        else -> Match.SURE
    }
}

private fun isOtherName(core: String, title: Title) =
    core in title.others && isLatin(core) != isLatin(title.core)

private fun isLatin(text: String) = text.none { it.isLetter() && it > '\u024f' }

private fun people(a: Described, b: Described): Match =
    when {
        a.people.isEmpty() || b.people.isEmpty() -> Match.DOUBTFUL
        a.people.none { it in b.people } -> Match.NONE
        else -> Match.SURE
    }

/** The same song by the same name can still be another recording. This only ever lowers a match. */
private fun performance(a: Described, b: Described): Match {
    val x = a.title
    val y = b.title
    val versions = x.versions + y.versions
    val isOther =
        a.players.none { it in b.players } ||
            (a.isWork || b.isWork) && !oneHoldsOther(a.players, b.players) ||
            x.guests.isNotEmpty() && y.guests.isNotEmpty() && x.guests.none { it in y.guests } ||
            // "(Remix)" does not say whose: its guests are all there is to know it by.
            "remix" in versions &&
                x.remixers.isEmpty() &&
                !(b.people.containsAll(x.guests) && a.people.containsAll(y.guests)) ||
            // "(Live)" does not say where, but its album does.
            "live" in versions &&
                x.others.isEmpty() &&
                !oneHoldsOther(a.album?.words.orEmpty(), b.album?.words.orEmpty())
    return if (isOther) Match.DOUBTFUL else Match.SURE
}

private fun oneHoldsOther(a: Collection<String>, b: Collection<String>) =
    a.containsAll(b) || b.containsAll(a)

/** A season, an episode or a chapter: its place says more than its title. */
private fun parts(a: Described, b: Described): Match {
    val x = a.item
    val y = b.item
    val numbers = maxOf(same(x.number, y.number), ifKnown(x.group, y.group))
    val first = x.parent
    val second = y.parent
    if (first == null || second == null) return maxOf(Match.DOUBTFUL, numbers, titles(a, b))
    return maxOf(
        numbers,
        if ((x.group == null) == (y.group == null)) Match.SURE else Match.DOUBTFUL,
        titles(Described(x.copy(title = first.title)), Described(y.copy(title = second.title))),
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
    val others = codes(b.codes)
    return codes(a.codes).any { (name, value) ->
        val code = bare(value)
        (codeKinds[name] ?: a.kind) == a.kind &&
            code.isNotEmpty() &&
            code == others[name]?.let(::bare)
    }
}

private fun bare(code: String) = code.filter(Char::isLetterOrDigit).lowercase()

private val partKinds = setOf(Kind.SEASON, Kind.EPISODE, Kind.CHAPTER)

/** The others speak of any kind. */
private val codeKinds = mapOf("isrc" to Kind.TRACK, "upc" to Kind.ALBUM, "isbn" to Kind.BOOK)
