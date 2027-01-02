package org.vehicoule.api

import kotlin.jvm.JvmInline

enum class Universe {
    MUSIC,
    VIDEO,
    BOOKS,
}

enum class Kind {
    TRACK,
    ALBUM,
    PLAYLIST,
    FILM,
    SERIES,
    SEASON,
    EPISODE,
    BOOK,
    CHAPTER,
    PERSON,
}

enum class Section {
    ANIME,
    COMIC,
    MANGA,
}

/**
 * Ours, never a provider's. The same item keeps the same one, in every list and after a restart.
 */
@JvmInline value class ItemId(val value: String)

/** One place in a list or in the queue. The same track twice has two of them. */
@JvmInline value class EntryId(val value: String)

/** Enough to show an item, open it, save it and share it. The UI gives it back whole. */
data class Item(
    val id: ItemId,
    val universe: Universe,
    val kind: Kind,
    val title: String,
    val section: Section? = null,
    val creators: List<Creator> = emptyList(),
    val durationMs: Long? = null,
    val year: Int? = null,
    val cover: Cover? = null,
    val codes: Codes = Codes(),
    /** The album of a track, the series of an episode. */
    val parent: Parent? = null,
    /** Track, episode, volume or chapter number, with its disc or season. */
    val number: Int? = null,
    val group: Int? = null,
    val count: Int? = null,
    val explicit: Boolean? = null,
    /** Set by the engine on what a plugin just gave. The UI only reads whether there is one. */
    val source: Source? = null,
)

/** With a [person], the name opens a page. */
data class Creator(val name: String, val person: ItemId? = null, val source: Source? = null)

/** The page behind the name of a [creator] of this item. Null when there is none. */
fun Item.personOf(creator: Creator): Item? =
    creator.person?.let {
        Item(it, universe, Kind.PERSON, creator.name, source = creator.source)
    }

/** The album of a track, the series of an episode, the book of a chapter. */
val Item.parentItem: Item?
    get() {
        val parent = parent ?: return null
        return Item(
            parent.id ?: return null,
            universe,
            kind.parent ?: return null,
            parent.title,
            source = parent.source,
        )
    }

/** What an item of this kind is inside of. */
val Kind.parent: Kind?
    get() =
        when (this) {
            Kind.TRACK -> Kind.ALBUM
            Kind.SEASON,
            Kind.EPISODE -> Kind.SERIES
            Kind.BOOK,
            Kind.CHAPTER -> Kind.BOOK
            else -> null
        }

data class Parent(val title: String, val id: ItemId? = null, val source: Source? = null)

/** Addresses the image loader understands. [small] is for lists. */
data class Cover(val large: String, val small: String? = null)

data class Codes(
    val isrc: String? = null,
    val upc: String? = null,
    val isbn: String? = null,
    val imdb: String? = null,
    val tmdb: String? = null,
    val musicbrainz: String? = null,
)

data class Source(val plugin: String, val id: String)

data class Entry(val id: EntryId, val item: Item)

/** Asks for the rest of a list. Given back as it is. */
@JvmInline value class Next(val value: String)

data class ItemList(val items: List<Item>, val next: Next? = null) {
    /** With the page that followed. A plugin may give an item again: it is kept once. */
    operator fun plus(more: ItemList) =
        ItemList((items + more.items).distinctBy { it.id }, more.next)
}

/** Without a [title], the screen names it after the kind of its [items]. */
data class Row(val title: String, val items: List<Item>, val more: Place? = null)
