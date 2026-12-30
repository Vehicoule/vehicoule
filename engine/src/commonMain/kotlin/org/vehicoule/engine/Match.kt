package org.vehicoule.engine

import kotlin.math.abs
import org.vehicoule.api.Item

internal enum class Match {
    SURE,
    /** Never played or merged: the user is asked. */
    DOUBTFUL,
    NONE,
}

private const val SameLengthMs = 2_000L

/**
 * Whether two descriptions speak of the same thing. The only judge, for search results, for another
 * provider, for a local file and for a backup. The order of the two does not matter.
 */
// ponytail: strict on purpose, block 5 teaches it versions, collaborators and other spellings.
internal fun compare(a: Item, b: Item): Match {
    if (a.universe != b.universe || a.kind != b.kind) return Match.NONE
    val others = codes(b.codes)
    if (codes(a.codes).any { (name, value) -> others[name].equals(value, ignoreCase = true) })
        return Match.SURE
    if (fold(a.title) != fold(b.title)) return Match.NONE
    val names = b.creators.map { fold(it.name) }
    if (a.creators.none { fold(it.name) in names }) return Match.NONE
    val first = a.durationMs
    val second = b.durationMs
    val sameLength = first != null && second != null && abs(first - second) <= SameLengthMs
    return if (sameLength) Match.SURE else Match.DOUBTFUL
}

/** What [choose] decided among the candidates a plugin returned. */
internal sealed interface Choice {
    data class Sure(val item: Item) : Choice

    data class Doubtful(val items: List<Item>) : Choice

    data object None : Choice
}

/** Picks the best match for [wanted] among [candidates], breaking ties among SURE ones only. */
internal fun choose(wanted: Item, candidates: List<Item>): Choice = TODO()
