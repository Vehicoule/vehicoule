package org.vehicoule.api

import kotlinx.coroutines.flow.StateFlow

interface Downloads {
    /**
     * Apart from the lists, like [Library.marks]. The items are on the shelf [Shelf.DOWNLOADED].
     */
    val states: StateFlow<Map<ItemId, Download>>
    val storage: StateFlow<Storage>

    /** An album, a series or a user list brings what it holds. */
    suspend fun start(item: Item)

    suspend fun startList(list: ItemId)

    fun pause(ids: Set<ItemId>)

    fun resume(ids: Set<ItemId>)

    /** A track also wanted by another album or list stays. */
    suspend fun remove(ids: Set<ItemId>)
}

data class Download(
    val status: DownloadStatus,
    val bytes: Long = 0,
    val totalBytes: Long? = null,
    val problem: Problem? = null,
)

enum class DownloadStatus {
    WAITING,
    RUNNING,
    PAUSED,
    DONE,
    FAILED,
}

data class Storage(val usedBytes: Long = 0, val freeBytes: Long = 0)
