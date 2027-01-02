package org.vehicoule.api

import kotlinx.coroutines.flow.StateFlow

interface Downloads {
    /**
     * Apart from the lists, like [Library.marks]. The items are on the shelves [Shelf.DOWNLOADED]
     * and [Shelf.DOWNLOADING]. An album or a list downloaded as a whole is here too, with the sum
     * of what it holds.
     */
    val states: StateFlow<Map<ItemId, Download>>

    /**
     * Asked for, and on no shelf: what an album holds is still being read, or something went wrong
     * before the first byte. [states] says which.
     */
    val asked: StateFlow<List<Item>>
    val storage: StateFlow<Storage>

    /** An album, a series or a playlist brings what it holds. Not for a person. */
    fun start(item: Item)

    /** Stays complete: what joins the list is downloaded, what leaves it is removed. */
    fun startList(list: ItemId)

    fun pause(ids: Set<ItemId>)

    fun resume(ids: Set<ItemId>)

    /**
     * Items, albums or lists. What an album or a list held stays when something else wants it. A
     * track asked for by itself goes, and the albums and lists that hold it do without it.
     */
    suspend fun remove(ids: Set<ItemId>)
}

data class Download(
    val status: DownloadStatus,
    val bytes: Long = 0,
    val totalBytes: Long? = null,
    /**
     * [Problem.OFFLINE] while it waits for the network, [Problem.NO_SPACE] when the limit or the
     * end of the disk paused it.
     */
    val problem: Problem? = null,
    /**
     * Of an album or a list: how many of its items are here, downloaded or in a folder of the user,
     * and how many it has.
     */
    val done: Int = 0,
    val count: Int = 0,
)

enum class DownloadStatus {
    WAITING,
    /** The device is only on mobile data, which [Preferences.downloadOnMobileData] refuses. */
    WAITING_FOR_WIFI,
    RUNNING,
    PAUSED,
    DONE,
    FAILED,
}

data class Storage(val usedBytes: Long = 0, val freeBytes: Long = 0)
