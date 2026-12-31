package org.vehicoule.app

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Engine
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe

private const val MEGABYTE = 1024L * 1024L
private val TEST_LIMITS: List<Pair<String, Long?>> =
    listOf(
        "No limit" to null,
        "1 MB" to 1L * MEGABYTE,
        "5 MB" to 5L * MEGABYTE,
        "50 MB" to 50L * MEGABYTE,
    )

/** Keep commands alive when their row scrolls off the test page. */
@Composable
internal fun downloadsSection(
    engine: Engine,
    found: List<Item>,
    saved: List<Item>,
    onDownload: () -> Unit,
): LazyListScope.() -> Unit {
    val scope = rememberCoroutineScope()
    val downloads = engine.downloads
    val states by downloads.states.collectAsState()
    val downloaded by
        remember(engine) {
                engine.library.shelf(Shelf.DOWNLOADED, Universe.MUSIC, trackOnly)
            }
            .collectAsState(emptyList())
    val lists by
        remember(engine) { engine.library.lists(Universe.MUSIC) }.collectAsState(emptyList())
    val tracks =
        remember(found, downloaded, saved) { downloadTracks(found, downloaded, saved.take(20)) }
    val shown = remember(tracks, lists) { tracks.map { it.id }.toSet() + lists.map { it.id } }

    @Composable
    fun DownloadRow(id: ItemId, title: String, start: (suspend () -> Unit)? = null) {
        val download = states[id]
        Line(title, formatDownloadDetail(download))
        Buttons {
            val ids = setOf(id)
            when (download?.status) {
                null ->
                    if (start != null)
                        TextButton({
                            onDownload()
                            scope.launch { start() }
                        }) {
                            Text("Download")
                        }
                DownloadStatus.DONE -> Unit
                DownloadStatus.PAUSED,
                DownloadStatus.FAILED -> TextButton({ downloads.resume(ids) }) { Text("Resume") }
                else -> TextButton({ downloads.pause(ids) }) { Text("Pause") }
            }
            if (download != null)
                TextButton({ scope.launch { downloads.remove(ids) } }) { Text("Remove") }
        }
    }

    return {
        item {
            val storage by downloads.storage.collectAsState()
            val preferences by engine.settings.values.collectAsState()
            Title("Downloads")
            Line(
                "Storage",
                "${formatBytes(storage.usedBytes)} used, ${formatBytes(storage.freeBytes)} free, limit: ${preferences.downloadLimitBytes?.let(::formatBytes) ?: "none"}",
            )
            Line(
                "Download on mobile data",
                if (preferences.downloadOnMobileData) "Allowed" else "Wi-Fi only",
            ) {
                Switch(
                    preferences.downloadOnMobileData,
                    { allowed ->
                        scope.launch {
                            engine.settings.set(preferences.copy(downloadOnMobileData = allowed))
                        }
                    },
                )
            }
            Buttons {
                TEST_LIMITS.forEach { (label, limit) ->
                    TextButton(
                        {
                            scope.launch {
                                engine.settings.set(preferences.copy(downloadLimitBytes = limit))
                            }
                        },
                        enabled = preferences.downloadLimitBytes != limit,
                    ) {
                        Text(label)
                    }
                }
            }
            if (states.isNotEmpty())
                Buttons {
                    val active = states.filterValues { it.status.isRunningOrWaiting() }.keys
                    val resumable = states.filterValues { it.status.isResumable() }.keys
                    TextButton({ downloads.pause(active) }, enabled = active.isNotEmpty()) {
                        Text("Pause all")
                    }
                    TextButton({ downloads.resume(resumable) }, enabled = resumable.isNotEmpty()) {
                        Text("Resume all")
                    }
                }
        }
        item {
            Title("Download tracks")
            if (tracks.isEmpty())
                Line("No tracks yet", "Add a folder or search with a plugin first")
        }
        items(tracks, key = { "download ${it.id.value}" }) { track ->
            DownloadRow(track.id, track.title) { downloads.start(track) }
        }
        item {
            Title("Download lists")
            Buttons {
                TextButton({
                    scope.launch {
                        engine.library.createList(
                            Universe.MUSIC,
                            "Test list ${lists.size + 1}",
                            tracks.take(2),
                        )
                    }
                }) {
                    Text("New test list")
                }
            }
        }
        items(lists, key = { "download list ${it.id.value}" }) { list ->
            DownloadRow(list.id, "${list.title} (${list.count})") { downloads.startList(list.id) }
        }
        items(states.keys.filterNot { it in shown }, key = { "other download ${it.value}" }) { id ->
            DownloadRow(id, id.value)
        }
    }
}

internal fun downloadTracks(
    found: List<Item>,
    downloaded: List<Item>,
    saved: List<Item>,
): List<Item> = (found + downloaded + saved).distinctBy { it.id }

internal fun DownloadStatus.isRunningOrWaiting(): Boolean =
    this == DownloadStatus.WAITING ||
        this == DownloadStatus.WAITING_FOR_WIFI ||
        this == DownloadStatus.RUNNING

internal fun DownloadStatus.isResumable(): Boolean =
    this == DownloadStatus.PAUSED || this == DownloadStatus.FAILED

internal fun formatDownloadDetail(download: Download?): String {
    if (download == null) return "Not downloaded"
    val total = download.totalBytes
    val progress =
        if (total != null) {
            "${formatBytes(download.bytes)} / ${formatBytes(total)}"
        } else {
            formatBytes(download.bytes)
        }
    val status =
        when (download.status) {
            DownloadStatus.WAITING -> "Waiting"
            DownloadStatus.WAITING_FOR_WIFI -> "Waiting for Wi-Fi"
            DownloadStatus.RUNNING -> "Downloading"
            DownloadStatus.PAUSED -> "Paused"
            DownloadStatus.DONE -> "Downloaded"
            DownloadStatus.FAILED -> "Failed"
        }
    val problem =
        when (download.problem) {
            null -> null
            Problem.NO_SPACE -> "No space left"
            Problem.OFFLINE -> "Offline"
            Problem.UNAVAILABLE -> "Unavailable"
            Problem.NOT_FOUND -> "Not found"
            Problem.PLUGIN_FAILED -> "Plugin failed"
            Problem.TOO_MANY_REQUESTS -> "Too many requests"
        }
    return listOfNotNull(status, progress, problem).joinToString(", ")
}

internal fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1_024L -> "$safe B"
        safe < 1_024L * 1_024L -> "${formatTenths(safe, 1_024L)} KB"
        safe < 1_024L * 1_024L * 1_024L -> "${formatTenths(safe, 1_024L * 1_024L)} MB"
        else -> "${formatTenths(safe, 1_024L * 1_024L * 1_024L)} GB"
    }
}

private fun formatTenths(value: Long, unit: Long): String {
    val whole = value / unit
    val frac = (value % unit) * 10 / unit
    return if (frac == 0L) "$whole" else "$whole.$frac"
}
