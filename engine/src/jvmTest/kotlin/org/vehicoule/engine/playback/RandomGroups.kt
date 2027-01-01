package org.vehicoule.engine.playback

import kotlinx.coroutines.channels.Channel
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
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
