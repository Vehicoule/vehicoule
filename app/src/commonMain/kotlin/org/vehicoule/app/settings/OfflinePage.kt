package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Cover
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Shelf
import org.vehicoule.api.UserList
import org.vehicoule.app.lists.Choice
import org.vehicoule.app.lists.Choices
import org.vehicoule.app.lists.Connected
import org.vehicoule.app.lists.Covers
import org.vehicoule.app.lists.Door
import org.vehicoule.app.lists.ItemRow
import org.vehicoule.app.lists.ListRow
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.PlayAll
import org.vehicoule.app.lists.by
import org.vehicoule.app.lists.grouped
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.rememberSeen
import org.vehicoule.app.lists.rememberUniverse
import org.vehicoule.app.lists.size
import org.vehicoule.app.lists.tracks
import org.vehicoule.app.lists.words
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.coming
import org.vehicoule.app.res.coming_part
import org.vehicoule.app.res.coming_paused
import org.vehicoule.app.res.coming_waits
import org.vehicoule.app.res.coming_waits_network
import org.vehicoule.app.res.coming_waits_room
import org.vehicoule.app.res.coming_waits_wifi
import org.vehicoule.app.res.device_remove
import org.vehicoule.app.res.download_settings
import org.vehicoule.app.res.offline
import org.vehicoule.app.res.offline_empty
import org.vehicoule.app.res.pause
import org.vehicoule.app.res.pause_all
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.ready
import org.vehicoule.app.res.resume
import org.vehicoule.app.res.resume_all
import org.vehicoule.app.res.room_free
import org.vehicoule.app.res.room_limit
import org.vehicoule.app.res.room_used
import org.vehicoule.app.res.tracks
import org.vehicoule.app.shell.Hinted
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.onRightClick
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.app.shell.rowMargin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.download
import org.vehicoule.design.res.pause
import org.vehicoule.design.res.settings

/** What is asked for as a whole: a song, an album or a playlist. */
private class Whole(
    val id: ItemId,
    val title: String,
    val by: String?,
    val covers: List<Cover>,
    /** A backup may give a playlist the identifier of an item. */
    val key: String,
)

private fun Item.whole() = Whole(id, title, by, listOfNotNull(cover), "item ${id.value}")

private fun UserList.whole() = Whole(id, title, null, covers, "list ${id.value}")

/** What is on the device or on its way there, and the room it takes. */
@Composable
internal fun OfflinePage() {
    val actions = LocalActions.current
    val universe = rememberUniverse()
    val downloads = actions.downloads
    val coming by
        rememberSeen("coming $universe") {
            actions.library.shelf(Shelf.DOWNLOADING, universe)
        }
    val ready by
        rememberSeen("ready $universe") { actions.library.shelf(Shelf.DOWNLOADED, universe) }
    val known by rememberSeen("lists $universe") { actions.library.lists(universe) }
    val lists = known.orEmpty()
    val asked by downloads.asked.collectAsState()
    // How far each one is moves all the time: only its own row reads it.
    val whole by
        remember(downloads) { downloads.states.map { all -> all.mapValues { it.value.status } } }
            .collectAsState(downloads.states.value.mapValues { it.value.status })

    val under =
        listsOnTheWay(lists, whole).map { it.whole() } +
            (asked.filter { it.universe == universe } + coming.orEmpty())
                .distinctBy { it.id }
                .map { it.whole() }
    val there = lists.filter { whole[it.id] == DownloadStatus.DONE }
    var shown by rememberSaveable { mutableIntStateOf(0) }

    OpenedPage(actions.places, stringResource(Res.string.offline)) {
        item("room") { Room() }
        if (under.isNotEmpty()) {
            heading("coming", { stringResource(Res.string.coming) }) { ForAll(under, whole) }
            items(under.size, { "coming ${under[it].key}" }, { "coming" }) { i ->
                ComingRow(under[i])
            }
        }
        val all = ready ?: return@OpenedPage loading()
        if (all.isEmpty() && there.isEmpty()) {
            if (under.isEmpty())
                nothing(Design.drawable.download) { stringResource(Res.string.offline_empty) }
            return@OpenedPage
        }
        heading("ready", { stringResource(Res.string.ready) })
        item("kinds") {
            Connected(
                listOf(Res.string.tracks, Res.string.albums, Res.string.playlists),
                shown,
                { shown = it },
                Modifier.block().padding(bottom = 12.dp),
            )
        }
        ready(shown, all, there)
    }
}

internal fun listsOnTheWay(lists: List<UserList>, states: Map<ItemId, DownloadStatus>) =
    lists.filter { list ->
        states[list.id].let { it != null && it != DownloadStatus.DONE }
    }

private fun LazyListScope.ready(shown: Int, all: List<Item>, lists: List<UserList>) {
    val empty = { nothing(Door.OFFLINE.icon) { stringResource(Res.string.offline_empty) } }
    when (shown) {
        0 -> {
            val tracks = all.filter { it.kind == Kind.TRACK }
            if (tracks.isEmpty()) return empty()
            item("play") { PlayAll(tracks) }
            tracks(tracks)
        }
        1 -> {
            val albums = all.filter { it.kind == Kind.ALBUM }
            if (albums.isEmpty()) return empty()
            wholes(albums)
        }
        else -> {
            // Those of the user, then those of the sources.
            val others = all.filter { it.kind == Kind.PLAYLIST }
            if (lists.isEmpty() && others.isEmpty()) return empty()
            items(lists.size, { "ready list ${lists[it].id.value}" }, { "row" }) {
                ListRow(lists[it])
            }
            wholes(others)
        }
    }
}

private fun LazyListScope.wholes(items: List<Item>) =
    items(items.size, { "ready ${items[it].id.value}" }, { "row" }) { i ->
        val places = LocalActions.current.places
        ItemRow(items[i], { places.open(items[i]) })
    }

/** How much the downloads take, of what they may take. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Room() {
    val actions = LocalActions.current
    val storage by actions.downloads.storage.collectAsState()
    val settings by actions.settings.values.collectAsState()
    val limit = settings.downloadLimitBytes
    val used = storage.usedBytes
    val whole = limit ?: (used + storage.freeBytes)
    Row(
        Modifier.padding(start = pageMargin(), end = pageMargin() - 12.dp).fillMaxWidth(),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
            LinearProgressIndicator(
                { if (whole <= 0) 0f else (used.toFloat() / whole).coerceIn(0f, 1f) },
                // The words under it say the same.
                Modifier.fillMaxWidth().clearAndSetSemantics {},
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            // One under the other where the text is large.
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(
                    stringResource(Res.string.room_used, size(used)),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    if (limit != null) stringResource(Res.string.room_limit, size(limit))
                    else stringResource(Res.string.room_free, size(storage.freeBytes)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Named(stringResource(Res.string.download_settings), under = true) {
            IconButton({ actions.places.open(DOWNLOADS) }, Controls.icon) {
                Icon(painterResource(Design.drawable.settings), it)
            }
        }
    }
}

private fun DownloadStatus?.stopped() =
    this == DownloadStatus.PAUSED || this == DownloadStatus.FAILED

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ForAll(under: List<Whole>, states: Map<ItemId, DownloadStatus>) {
    val downloads = LocalActions.current.downloads
    val ids = under.mapTo(HashSet()) { it.id }
    val stopped = ids.all { states[it].stopped() }
    Named(
        stringResource(if (stopped) Res.string.resume_all else Res.string.pause_all),
        under = true,
    ) {
        IconButton(
            { if (stopped) downloads.resume(ids) else downloads.pause(ids) },
            Controls.icon,
        ) {
            Icon(
                painterResource(if (stopped) Design.drawable.download else Design.drawable.pause),
                it,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ComingRow(whole: Whole) {
    val actions = LocalActions.current
    val downloads = actions.downloads
    val states = downloads.states.collectAsState()
    val download by remember(whole.id, states) { derivedStateOf { states.value[whole.id] } }
    var open by remember { mutableStateOf(false) }
    val stopped = download?.status.stopped()
    val ids = setOf(whole.id)
    val turn = { if (stopped) downloads.resume(ids) else downloads.pause(ids) }
    val verb = stringResource(if (stopped) Res.string.resume else Res.string.pause)
    val icon = if (stopped) Design.drawable.download else Design.drawable.pause
    SegmentedListItem(
        { open = true },
        ListItemDefaults.shapes(RectangleShape),
        Modifier.rowMargin().onRightClick { open = true },
        leadingContent = {
            Covers(whole.covers, MaterialTheme.shapes.medium, Modifier.size(48.dp))
        },
        trailingContent = {
            Box {
                Hinted(verb) { IconButton(turn, Controls.icon) { Icon(painterResource(icon), it) } }
                if (open)
                    Choices(
                        listOf(
                            listOf(
                                Choice(verb, icon, onClick = turn),
                                Choice(
                                    stringResource(Res.string.device_remove),
                                    Design.drawable.delete,
                                ) {
                                    actions.removeDownloads(ids)
                                },
                            ),
                        ),
                        { open = false },
                        whole.title,
                    )
            }
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    listOfNotNull(stateOf(download), whole.by).joinToString(" · "),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                LinearProgressIndicator(
                    { download.part() },
                    Modifier.fillMaxWidth().clearAndSetSemantics {},
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        },
        colors = ListItemDefaults.segmentedColors(containerColor = Color.Transparent),
        contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
    ) {
        Text(
            whole.title,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

/**
 * Of an album or a list, what is there of its items: the size of the whole is only known once its
 * last one has begun. Zero as long as nobody knows how large a single one is.
 */
internal fun Download?.part(): Float {
    val (here, whole) =
        when {
            this == null -> return 0f
            count > 0 -> done.toFloat() to count.toFloat()
            else -> bytes.toFloat() to (totalBytes ?: 0).toFloat()
        }
    return if (whole <= 0) 0f else (here / whole).coerceIn(0f, 1f)
}

@Composable
private fun stateOf(download: Download?): String {
    val total = download?.totalBytes
    val moving =
        when {
            download == null -> ""
            download.count > 0 ->
                stringResource(
                    Res.string.coming_part,
                    grouped(download.done),
                    grouped(download.count),
                )
            total != null ->
                stringResource(Res.string.coming_part, size(download.bytes), size(total))
            else -> size(download.bytes)
        }
    return when (download?.status) {
        DownloadStatus.RUNNING -> moving
        DownloadStatus.WAITING_FOR_WIFI -> stringResource(Res.string.coming_waits_wifi)
        DownloadStatus.PAUSED ->
            stringResource(
                if (download.problem == Problem.NO_SPACE) Res.string.coming_waits_room
                else Res.string.coming_paused,
            )
        DownloadStatus.FAILED -> // The name of who made it may follow.
        download.problem?.let { words(it).removeSuffix(".") }.orEmpty()
        else ->
            stringResource(
                if (download?.problem == Problem.OFFLINE) Res.string.coming_waits_network
                else Res.string.coming_waits,
            )
    }
}
