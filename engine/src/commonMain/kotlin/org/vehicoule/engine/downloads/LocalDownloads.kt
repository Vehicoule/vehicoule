package org.vehicoule.engine.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.vehicoule.api.Download
import org.vehicoule.api.Downloads
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Storage

/** Block 6. */
internal class LocalDownloads : Downloads {
    override val states: StateFlow<Map<ItemId, Download>> = MutableStateFlow(emptyMap())
    override val storage: StateFlow<Storage> = MutableStateFlow(Storage())

    override suspend fun start(item: Item): Unit = TODO()

    override suspend fun startList(list: ItemId): Unit = TODO()

    override fun pause(ids: Set<ItemId>): Unit = TODO()

    override fun resume(ids: Set<ItemId>): Unit = TODO()

    override suspend fun remove(ids: Set<ItemId>): Unit = TODO()
}
