package org.vehicoule.app.demo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Downloads
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Storage

/** Nothing moves by itself. With [samples], one of each state. */
internal class DemoDownloads(samples: Boolean) : Downloads {
    override val states =
        MutableStateFlow(
            if (!samples) emptyMap()
            else
                buildMap {
                    val albums = DemoItems.albums
                    val whole = DemoItems.tracks.filter { it.parent?.id == albums[0].id }
                    for (item in whole + albums[0]) put(
                        item.id,
                        Download(DownloadStatus.DONE, 9_400_000, 9_400_000),
                    )
                    put(LIST, Download(DownloadStatus.RUNNING, 31_200_000, 84_000_000))
                    for ((album, state) in albums.drop(1).zip(COMING)) put(album.id, state)
                },
        )
    override val asked = MutableStateFlow(emptyList<Item>())
    override val storage =
        MutableStateFlow(if (samples) Storage(8_240_000_000, 61_000_000_000) else Storage())

    override fun start(item: Item) = put(setOf(item.id), Download(DownloadStatus.WAITING))

    override fun startList(list: ItemId) = put(setOf(list), Download(DownloadStatus.WAITING))

    override fun pause(ids: Set<ItemId>) = change(ids, DownloadStatus.PAUSED)

    override fun resume(ids: Set<ItemId>) = change(ids, DownloadStatus.RUNNING)

    override suspend fun remove(ids: Set<ItemId>) = states.update { it - ids }

    private fun put(ids: Set<ItemId>, download: Download) = states.update {
        it + ids.associateWith { download }
    }

    private fun change(ids: Set<ItemId>, status: DownloadStatus) = states.update { all ->
        all.mapValues { (id, download) ->
            if (id !in ids || download.status == DownloadStatus.DONE) download
            else download.copy(status = status, problem = null)
        }
    }

    private companion object {
        val LIST = ItemId("list-sunday")
        val COMING =
            listOf(
                Download(DownloadStatus.RUNNING, 48_700_000, 112_000_000),
                Download(DownloadStatus.WAITING),
                Download(DownloadStatus.WAITING_FOR_WIFI, 0, 73_000_000),
                Download(DownloadStatus.PAUSED, 12_000_000, 90_000_000),
                Download(DownloadStatus.PAUSED, 60_000_000, 90_000_000, Problem.NO_SPACE),
                Download(DownloadStatus.FAILED, problem = Problem.UNAVAILABLE),
            )
    }
}
