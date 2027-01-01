package org.vehicoule.engine.playback

import kotlinx.coroutines.channels.Channel
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

/** An album being read: for `playAll` when [whole], else added. */
internal class Group(val id: String, val u: Universe, val whole: Boolean) {
    val ch = Channel<List<Item>>(Channel.UNLIMITED)
    var at: ItemId? = null
    var sh = false
    var problem: Problem? = null
    var closed = false
    var opened = false
    var pages = 0
    var items = 0
}

/** What the queue of a universe must hold, by the rules and not by the player. */
internal class Expected {
    val added = mutableSetOf<ItemId>()
    val pending = mutableListOf<Group>()
    val albums = HashMap<String, MutableList<ItemId>>()
    var moved = false

    /** As it was last shown. */
    var kept = PlayQueue()
}

/** One command and what it is about. The numbers are read as each command needs. */
internal data class Op(val k: String, val a: Int = 0, val b: Int = 0, val c: Int = 0)

internal class Broken(message: String) : Exception(message)

internal val SONGS = listOf(Kind.TRACK, Kind.EPISODE, Kind.CHAPTER)
internal val GROUPS = listOf(Kind.ALBUM, Kind.SERIES, Kind.PLAYLIST)
internal val PROBLEMS = listOf(null, null, Problem.OFFLINE, Problem.PLUGIN_FAILED)
internal val KINDS =
    ("play play playAll playAll radio page page page gend gend rrep add add add " +
            "pause resume stop resU resU next prev jump move remove shuffle repeat " +
            "end fail cold restart full unread dbok")
        .split(' ')
