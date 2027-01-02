package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.UserList
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.a_playlist
import org.vehicoule.app.res.album
import org.vehicoule.app.res.artist
import org.vehicoule.app.res.downloaded
import org.vehicoule.app.res.like
import org.vehicoule.app.res.more
import org.vehicoule.app.res.take_out
import org.vehicoule.app.res.your_playlist
import org.vehicoule.app.shell.Hinted
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.onRightClick
import org.vehicoule.app.shell.rowMargin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.downloaded
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.more
import org.vehicoule.design.trim

/**
 * The tracks of a page. Touching one plays them all from there. When only a part is shown here,
 * [all] is the whole of them, and this part starts at [from]. When even more of them are to come,
 * they are those of [inside].
 */
internal fun LazyListScope.tracks(
    tracks: List<Item>,
    numbered: Boolean = false,
    key: (Int) -> String = { tracks[it].id.value },
    all: List<Item> = tracks,
    from: Int = 0,
    inside: Item? = null,
    onTakeOut: ((Int) -> Unit)? = null,
) =
    items(tracks.size, { "track ${key(it)}" }, { "track" }) { i ->
        val actions = LocalActions.current
        ItemRow(
            tracks[i],
            {
                if (inside != null) actions.play(inside, tracks[i]) else actions.play(all, from + i)
            },
            number = if (numbered) i + 1 else null,
            onTakeOut = onTakeOut?.let { { it(i) } },
        )
    }

/**
 * One line for one item. A track has its duration and its heart, all have their menu. In ink when
 * it plays, unless not [current]. Among other kinds, an album or a person says what it is: [named].
 * A row with a [handle] has it in place of the button of its menu.
 */
@Composable
internal fun ItemRow(
    item: Item,
    onClick: () -> Unit,
    number: Int? = null,
    onTakeOut: (() -> Unit)? = null,
    takeOut: StringResource = Res.string.take_out,
    current: Boolean = true,
    named: Boolean = false,
    modifier: Modifier = Modifier.rowMargin(),
    handle: @Composable (() -> Unit)? = null,
) {
    val actions = LocalActions.current
    val track = item.kind == Kind.TRACK
    // Read for this row alone: a heart does not compose the others again.
    val state by remember(actions, item.id) { derivedStateOf { actions.stateOf(item.id) } }
    val large = LocalDensity.current.fontScale > 1.3f
    val length = item.durationMs?.takeIf { track }?.let(::wholeTime)
    val kind =
        when (item.kind.takeIf { named }) {
            Kind.ALBUM -> stringResource(Res.string.album)
            Kind.PERSON -> stringResource(Res.string.artist)
            Kind.PLAYLIST -> stringResource(Res.string.a_playlist)
            else -> null
        }
    val row =
        @Composable { it: Modifier ->
            LineRow(
                item.title,
                // Beside large text there is no room for the length.
                listOfNotNull(
                        length.takeIf { large },
                        kind,
                        item.by.takeIf { item.kind != Kind.PERSON },
                    )
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(" · "),
                onClick,
                leading = {
                    if (number != null) Number(number)
                    else
                        Cover(
                            item.cover,
                            if (item.kind == Kind.PERSON) CircleShape
                            else MaterialTheme.shapes.medium,
                            Modifier.size(Leading),
                            iconOf(item.kind),
                        )
                },
                enabled = state.there,
                current = current && track && state.current,
                modifier = it,
                handle = handle,
                downloaded = state.onDevice,
                trailing = {
                    if (track) {
                        if (length != null && !large)
                            Text(length, style = MaterialTheme.typography.bodySmall)
                        Heart(
                            state.liked,
                            if (current && state.current) LocalContentColor.current
                            else MaterialTheme.colorScheme.onSurface,
                        ) {
                            actions.like(item, it)
                        }
                    }
                },
            ) { open, onOpen ->
                ItemMenu(item, open, onOpen, onTakeOut, takeOut)
            }
        }
    // A pointer has the menu.
    if (onTakeOut == null || LocalFrame.current.wide) row(modifier)
    else Leaving(onTakeOut, modifier) { row(Modifier) }
}

private data class RowState(
    val liked: Boolean,
    val there: Boolean,
    val onDevice: Boolean,
    val current: Boolean,
)

private fun Actions.stateOf(id: ItemId) =
    RowState(id in marks.liked, id !in marks.unavailable, id in onDevice, now?.shows(id) == true)

@Composable
internal fun ListRow(list: UserList, named: Boolean = false) {
    val actions = LocalActions.current
    LineRow(
        list.title,
        if (named) "${stringResource(Res.string.your_playlist)} · ${trackCount(list.count)}"
        else trackCount(list.count),
        { actions.places.open(pageOf(list.id)) },
        leading = { Covers(list.covers, MaterialTheme.shapes.medium, Modifier.size(Leading)) },
        downloaded = list.id in actions.onDevice,
    ) { open, onOpen ->
        ListMenu(list, open, onOpen)
    }
}

private val Leading = 48.dp

@Composable
private fun Number(number: Int) =
    Text(
        "$number",
        Modifier.widthIn(min = Leading),
        textAlign = TextAlign.Center,
        maxLines = 1,
        style = MaterialTheme.typography.titleSmall,
    )

/** Only said of the one that plays: a screen reader would call all the others "not selected". */
internal fun Modifier.playingNow(yes: Boolean) = if (yes) semantics { selected = true } else this

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MoreButton(onClick: () -> Unit) =
    Hinted(stringResource(Res.string.more)) {
        IconButton(onClick, Controls.icon) {
            Icon(painterResource(Design.drawable.more), it, Modifier.size(Small))
        }
    }

/** The icons at the end of a row: a little smaller than elsewhere, the names come first. */
internal val Small = 22.dp

/**
 * As on the boards: the cover and 8 dp over and under it. The official line of two texts has 72 at
 * least. Large text needs what it needs.
 */
@Composable
internal fun lineHeight(): Modifier =
    with(LocalDensity.current) {
        if (fontScale > 1.3f) Modifier
        else Modifier.height(max(Leading + 16.dp, 24.sp.toDp() + 20.sp.toDp() + 16.dp))
    }

/** The official line of a list, with nothing behind it but the ink of the [current] one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LineRow(
    title: String,
    second: String?,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    enabled: Boolean = true,
    current: Boolean = false,
    downloaded: Boolean = false,
    modifier: Modifier = Modifier.rowMargin(),
    trailing: @Composable () -> Unit = {},
    handle: @Composable (() -> Unit)? = null,
    menu: @Composable (Open?, (Open?) -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf<Open?>(null) }
    val colors = MaterialTheme.colorScheme
    // Not its `selected` version: a screen reader would call the row a radio button.
    SegmentedListItem(
        onClick,
        shapes =
            // Its corners are trimmed below: the component would cut them again on each frame.
            if (current)
                ListItemDefaults.shapes(
                    RectangleShape,
                    pressedShape = RectangleShape,
                    focusedShape = RectangleShape,
                    hoveredShape = RectangleShape,
                )
            // Square at rest: a curve would cut each row again while it scrolls.
            else ListItemDefaults.shapes(RectangleShape),
        modifier =
            modifier
                .then(
                    if (current) Modifier.trim(MaterialTheme.shapes.large, colors.surface)
                    else Modifier,
                )
                .then(lineHeight())
                .onRightClick { open = Open.MENU }
                .playingNow(current),
        enabled = enabled,
        leadingContent = leading,
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                trailing()
                Box {
                    // A row that is off takes no long press: its menu still has to open.
                    if (handle == null || !enabled) MoreButton { open = Open.MENU } else handle()
                    menu(open) { open = it }
                }
                if (!enabled) handle?.invoke()
            }
        },
        supportingContent =
            if (second == null && !downloaded) null
            else {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (downloaded)
                            Icon(
                                painterResource(Design.drawable.downloaded),
                                stringResource(Res.string.downloaded),
                                Modifier.padding(end = 4.dp).size(16.dp),
                            )
                        Text(second.orEmpty(), overflow = TextOverflow.Ellipsis, maxLines = 1)
                    }
                }
            },
        onLongClick = { open = Open.MENU },
        onLongClickLabel = stringResource(Res.string.more),
        colors =
            if (current)
                ListItemDefaults.segmentedColors(
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                    leadingContentColor = colors.onSecondaryContainer,
                    trailingContentColor = colors.onSecondaryContainer,
                    supportingContentColor = colors.outlineVariant,
                )
            else ListItemDefaults.segmentedColors(containerColor = Color.Transparent),
        contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
    ) {
        Text(
            title,
            overflow = TextOverflow.Ellipsis,
            maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1,
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Heart(
    liked: Boolean,
    on: Color = MaterialTheme.colorScheme.onSurface,
    onChange: (Boolean) -> Unit,
) =
    Hinted(stringResource(Res.string.like)) {
        IconToggleButton(
            liked,
            onChange,
            Controls.toggle,
            // Liked, it is in the colour of the titles around it, on the page as on the ink.
            colors =
                IconButtonDefaults.iconToggleButtonColors(
                    contentColor = LocalContentColor.current,
                    checkedContentColor = on,
                ),
        ) {
            Icon(
                painterResource(if (liked) Design.drawable.heart_on else Design.drawable.heart),
                it,
                Modifier.size(Small),
            )
        }
    }
