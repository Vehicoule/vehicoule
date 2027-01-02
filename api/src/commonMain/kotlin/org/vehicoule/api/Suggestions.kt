package org.vehicoule.api

/** What Home puts forward from what the user has. Nothing is there without enough to show. */
data class Suggestions(
    /** One album. */
    val album: Suggestion? = null,
    /** Tracks, in the order they play. */
    val mixes: List<Suggestion> = emptyList(),
    /** Each [Reason] once, the items all of one kind. */
    val rows: List<Suggestion> = emptyList(),
)

data class Suggestion(
    val reason: Reason,
    val items: List<Item>,
    /** The person of [Reason.PERSON], the album of [Reason.SAME_PEOPLE]. */
    val from: Item? = null,
    /** 1990, of [Reason.DECADE]. */
    val decade: Int? = null,
)

enum class Reason {
    // An album, a mix, or tracks.
    /** Loved, and not heard for long. */
    FORGOTTEN,
    OFTEN,
    NEVER_PLAYED,
    /** An album, when there is nothing more to say of it. */
    KEPT,

    // Mixes.
    PERSON,
    DECADE,
    LIKED,

    // Rows.
    /** Other albums of whom was heard last. */
    SAME_PEOPLE,
    /** Tracks of those heard these days, not heard themselves. */
    NOW,
    /** People, the most played first. */
    PEOPLE,
    /** Albums, the last added first. */
    ADDED,
}
