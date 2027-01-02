package org.vehicoule.app.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Entry
import org.vehicoule.api.ItemId
import org.vehicoule.api.UserList
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.edit_list
import org.vehicoule.app.res.playlist_empty
import org.vehicoule.app.res.playlist_gone
import org.vehicoule.app.res.take_out
import org.vehicoule.app.shell.Hinted
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.rowMargin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.playlist
import org.vehicoule.design.res.take_out

/**
 * The name and the order of a playlist. Each change is written at once: leaving the page, however
 * it is done, loses nothing.
 */
@Composable
internal fun EditPage(id: ItemId) {
    val actions = LocalActions.current
    val shown = rememberUserList(id)
    val entries by rememberSeen("entries ${id.value}") { actions.library.entries(id) }

    // What is written, and not read again yet.
    var writing by remember { mutableIntStateOf(0) }
    var failures by remember { mutableIntStateOf(0) }
    val written = { done: Boolean ->
        writing--
        if (!done) failures++
    }
    val scroll = rememberLazyListState()
    val rows =
        rememberMoving<Entry>(
            scroll,
            // The name, and on a computer the title of the page.
            above = if (LocalFrame.current.wide) 2 else 1,
            { "entry ${it.id.value}" },
            first = entries.orEmpty(),
        ) { entry, before ->
            writing++
            actions.move(entry.id, before?.id, written)
        }
    // The rows are others when the window becomes wide or narrow.
    LaunchedEffect(rows, entries, failures) {
        var read = entries ?: return@LaunchedEffect
        // The screen is ahead of what was read: nothing is taken from under the finger, and it is
        // read again after the last change.
        while (rows.held != null || writing > 0) {
            snapshotFlow { rows.held == null && writing == 0 }.first { it }
            read = actions.library.entries(id).firstOrNull() ?: read
        }
        rows.items.clear()
        rows.items += read
    }
    val focus = LocalFocusManager.current
    OpenedPage(actions.places, stringResource(Res.string.edit_list), scroll) {
        if (shown.gone)
            return@OpenedPage nothing(Design.drawable.playlist) {
                stringResource(Res.string.playlist_gone)
            }
        val list = shown.list
        // Both at once: a list keeps its first row in place, and the name would come above it.
        if (list == null || entries == null) return@OpenedPage loading()
        item("name") { ListName(list) }
        if (rows.items.isEmpty() && entries?.isEmpty() == true)
            nothing(Design.drawable.playlist) { stringResource(Res.string.playlist_empty) }
        items(rows.items.size, { rows.key(rows.items[it]) }, { "entry" }) { i ->
            val entry = rows.items[i]
            // The keyboard would hide what is offered next.
            EntryRow(rows, entry, i, moved(rows, entry), { focus.clearFocus() }) {
                if (rows.held == null && rows.items.remove(entry)) {
                    focus.clearFocus()
                    writing++
                    actions.takeOut(id, entry, rows.items.drop(i), written)
                }
            }
        }
    }
}

@Composable
private fun ListName(list: UserList) {
    val actions = LocalActions.current
    var name by
        rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(list.title))
        }
    var saved by rememberSaveable { mutableStateOf(list.title) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val save by rememberUpdatedState {
        val title = name.text.trim()
        if (title.isEmpty()) name = TextFieldValue(saved)
        else if (title != saved) {
            saved = title
            actions.rename(list, title)
        }
    }
    // It may have another name since, from a menu elsewhere.
    LaunchedEffect(list.title) {
        if (!focused && list.title != saved) {
            saved = list.title
            name = TextFieldValue(saved)
        }
    }
    // Back may be touched while the keyboard is still there.
    DisposableEffect(Unit) { onDispose { save() } }
    Row(
        Modifier.block().padding(bottom = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Covers(list.covers, MaterialTheme.shapes.large, Modifier.size(80.dp))
        WordsField(
            Asked.PLAYLIST_NAME,
            name,
            { name = it },
            Modifier.weight(1f).onFocusChanged {
                if (focused && !it.isFocused) save()
                focused = it.isFocused
            },
        ) {
            focus.clearFocus()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EntryRow(
    moving: Moving<Entry>,
    entry: Entry,
    place: Int,
    modifier: Modifier,
    onHold: () -> Unit,
    onTakeOut: () -> Unit,
) {
    val held = moving.held == moving.key(entry)
    val ground = MaterialTheme.colorScheme.surfaceContainer
    val large = LocalDensity.current.fontScale > 1.3f
    val length = entry.item.durationMs?.let(::wholeTime)
    // Beside large text there is no room for the length, as in the other rows.
    val second =
        listOfNotNull(length.takeIf { large }, entry.item.by)
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")
    ListItem(
        modifier =
            modifier
                .rowMargin()
                .then(lineHeight())
                .then(
                    if (held) Modifier.background(ground, MaterialTheme.shapes.large) else Modifier,
                ),
        shapes = ListItemDefaults.shapes(RectangleShape),
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Handle(moving, entry, place, onHold)
                Cover(entry.item.cover, MaterialTheme.shapes.medium, Modifier.size(48.dp))
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (length != null && !large)
                    Text(length, style = MaterialTheme.typography.bodySmall)
                Hinted(stringResource(Res.string.take_out)) {
                    IconButton(onTakeOut, Controls.icon) {
                        Icon(painterResource(Design.drawable.take_out), it, Modifier.size(Small))
                    }
                }
            }
        },
        supportingContent =
            second?.let {
                { Text(it, overflow = TextOverflow.Ellipsis, maxLines = 1) }
            },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        contentPadding = PaddingValues(start = 0.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
    ) {
        Text(
            entry.item.title,
            overflow = TextOverflow.Ellipsis,
            maxLines = if (large) 2 else 1,
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

internal const val EDIT = "edit "
