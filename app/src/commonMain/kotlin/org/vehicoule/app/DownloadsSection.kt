package org.vehicoule.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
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

/** Bare controls to try downloads, storage limits, mobile data, tracks and lists on [TestPage]. */
@Composable
internal fun DownloadsSection(engine: Engine, found: List<Item> = emptyList()) {
    val scope = rememberCoroutineScope()
    val states by engine.downloads.states.collectAsState()
    val storage by engine.downloads.storage.collectAsState()
    val preferences by engine.settings.values.collectAsState()
    val savedFlow =
        remember(engine) { engine.library.shelf(Shelf.SAVED, Universe.MUSIC, trackOnly) }
    val downloadedFlow =
        remember(engine) { engine.library.shelf(Shelf.DOWNLOADED, Universe.MUSIC, trackOnly) }
    val listsFlow = remember(engine) { engine.library.lists(Universe.MUSIC) }
    val saved by savedFlow.collectAsState(emptyList())
    val downloaded by downloadedFlow.collectAsState(emptyList())
    val lists by listsFlow.collectAsState(emptyList())

    val tracks =
        remember(found, downloaded, saved, states) {
            (found + downloaded + saved.filter { it.id in states } + saved)
                .distinctBy { it.id }
                .take(20)
        }
    val shownIds =
        remember(tracks, lists) { tracks.map { it.id }.toSet() + lists.map { it.id }.toSet() }
    val extraStates = remember(states, shownIds) { states.filterKeys { it !in shownIds } }

    Column {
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
                checked = preferences.downloadOnMobileData,
                onCheckedChange = { allowed ->
                    scope.launch {
                        engine.settings.set(preferences.copy(downloadOnMobileData = allowed))
                    }
                },
            )
        }
        Buttons {
            TEST_LIMITS.forEach { (label, limit) ->
                val selected = preferences.downloadLimitBytes == limit
                if (selected) {
                    Button({
                        scope.launch {
                            engine.settings.set(preferences.copy(downloadLimitBytes = limit))
                        }
                    }) {
                        Text(label)
                    }
                } else {
                    TextButton({
                        scope.launch {
                            engine.settings.set(preferences.copy(downloadLimitBytes = limit))
                        }
                    }) {
                        Text(label)
                    }
                }
            }
        }
        val activeIds = states.filterValues { it.status.isRunningOrWaiting() }.keys
        val resumableIds = states.filterValues { it.status.isResumable() }.keys
        if (states.isNotEmpty()) {
            Buttons {
                TextButton(
                    { engine.downloads.pause(activeIds) },
                    enabled = activeIds.isNotEmpty(),
                ) {
                    Text("Pause all")
                }
                TextButton(
                    { engine.downloads.resume(resumableIds) },
                    enabled = resumableIds.isNotEmpty(),
                ) {
                    Text("Resume all")
                }
            }
        }

        Title("Download tracks")
        if (tracks.isEmpty()) {
            Line("No tracks yet", "Add a folder or search with a plugin first")
        }
        tracks.forEach { track ->
            val download = states[track.id]
            Line(track.title, formatDownloadDetail(download)) {
                DownloadActions(
                    download = download,
                    onStart = { scope.launch { engine.downloads.start(track) } },
                    onPause = { engine.downloads.pause(setOf(track.id)) },
                    onResume = { engine.downloads.resume(setOf(track.id)) },
                    onRemove = { scope.launch { engine.downloads.remove(setOf(track.id)) } },
                )
            }
        }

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
        lists.forEach { list ->
            val download = states[list.id]
            Line(list.title, "${list.count} items — ${formatDownloadDetail(download)}") {
                DownloadActions(
                    download = download,
                    onStart = { scope.launch { engine.downloads.startList(list.id) } },
                    onPause = { engine.downloads.pause(setOf(list.id)) },
                    onResume = { engine.downloads.resume(setOf(list.id)) },
                    onRemove = { scope.launch { engine.downloads.remove(setOf(list.id)) } },
                )
            }
        }

        extraStates.forEach { (id: ItemId, download: Download) ->
            Line(id.value, formatDownloadDetail(download)) {
                DownloadActions(
                    download = download,
                    onStart = null,
                    onPause = { engine.downloads.pause(setOf(id)) },
                    onResume = { engine.downloads.resume(setOf(id)) },
                    onRemove = { scope.launch { engine.downloads.remove(setOf(id)) } },
                )
            }
        }
    }
}

@Composable
private fun DownloadActions(
    download: Download?,
    onStart: (() -> Unit)?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    Row {
        when {
            download == null && onStart != null -> TextButton(onStart) { Text("Download") }
            download != null && download.status.isRunningOrWaiting() ->
                TextButton(onPause) { Text("Pause") }
            download != null && download.status.isResumable() ->
                TextButton(onResume) { Text("Resume") }
        }
        if (download != null) {
            TextButton(onRemove) { Text("Remove") }
        }
    }
}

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
    return listOfNotNull(download.status.name, progress, download.problem?.name).joinToString(", ")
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
    val tenths = (value * 10L) / unit
    val whole = tenths / 10L
    val frac = tenths % 10L
    return if (frac == 0L) "$whole" else "$whole.$frac"
}
