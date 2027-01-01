package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.artists
import org.vehicoule.app.res.as_covers
import org.vehicoule.app.res.as_rows
import org.vehicoule.app.res.library
import org.vehicoule.app.res.library_empty
import org.vehicoule.app.res.new_playlist
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.playlists_empty
import org.vehicoule.app.res.questions_count
import org.vehicoule.app.res.questions_why
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.res.sort_added
import org.vehicoule.app.res.sort_by
import org.vehicoule.app.res.sort_creator
import org.vehicoule.app.res.sort_title
import org.vehicoule.app.res.tracks
import org.vehicoule.app.settings.Alone
import org.vehicoule.app.settings.SettingRow
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.PageList
import org.vehicoule.app.shell.blockColors
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.grid
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.help
import org.vehicoule.design.res.music_library
import org.vehicoule.design.res.open
import org.vehicoule.design.res.playlist
import org.vehicoule.design.res.rows
import org.vehicoule.design.res.shuffle

/** What the library shows. Each one keeps its own order and its own look. */
private enum class Filter(val title: StringResource, val kind: Kind?) {
    ALBUMS(Res.string.albums, Kind.ALBUM),
    TRACKS(Res.string.tracks, Kind.TRACK),
    PLAYLISTS(Res.string.playlists, null),
    ARTISTS(Res.string.artists, Kind.PERSON),
}

/** What is mine: the doors to what I like and heard, then everything I kept. */
@Composable
internal fun LibraryPage() {
    val actions = LocalActions.current
    val places = actions.places
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val filter = Filter.entries[chosen]
    // One digit for each filter.
    var orders by rememberSaveable { mutableStateOf("0000") }
    var looks by rememberSaveable { mutableStateOf("1011") }
    val sort = Sort.entries[orders[chosen].digitToInt()]
    val covers = looks[chosen] == '1'
    val kept by rememberSeen("kept $filter $sort") { actions.library.kept(filter, sort) }
    val questions by actions.library.questions.collectAsState()
    BoxWithConstraints {
        val columns = (maxWidth / 176.dp).toInt().coerceAtLeast(2)
        PageList(places, stringResource(Res.string.library)) {
            if (questions.isNotEmpty())
                item("questions") {
                    // As wide as the doors under it.
                    Box(
                        Modifier.widthIn(max = DoorsWidth + pageMargin() * 2)
                            .padding(bottom = 16.dp),
                    ) {
                        SettingRow(
                            Alone,
                            pluralStringResource(
                                Res.plurals.questions_count,
                                questions.size,
                                questions.size,
                            ),
                            stringResource(Res.string.questions_why),
                            Design.drawable.help,
                            leads = true,
                        ) {
                            places.open(QUESTIONS)
                        }
                    }
                }
            item("doors") { Doors() }
            item("filter") {
                Connected(
                    Filter.entries.map { it.title },
                    chosen,
                    { chosen = it },
                    Modifier.margin().padding(top = 16.dp),
                )
            }
            item("order") {
                Order(
                    filter,
                    sort,
                    { orders = orders.with(chosen, it.ordinal) },
                    covers,
                    { looks = looks.with(chosen, if (it) 1 else 0) },
                    kept?.takeIf { it.filter == filter }?.items.orEmpty(),
                )
            }
            val shown = kept ?: return@PageList loading()
            val asCovers = looks[shown.filter.ordinal] == '1'
            if (shown.filter == Filter.PLAYLISTS) playlists(shown.lists, asCovers, columns)
            else kept(shown.items, shown.filter, asCovers, columns)
        }
    }
}

private fun String.with(index: Int, digit: Int) = replaceRange(index, index + 1, "$digit")

/** What was read, with the [filter] it was read for: another one may be chosen before it comes. */
private class Kept(
    val filter: Filter,
    val items: List<Item> = emptyList(),
    val lists: List<UserList> = emptyList(),
)

private fun Library.kept(filter: Filter, sort: Sort): Flow<Kept> =
    when (filter) {
        Filter.PLAYLISTS -> lists(Universe.MUSIC).map { Kept(filter, lists = it) }
        Filter.ARTISTS -> shelf(Shelf.PEOPLE, Universe.MUSIC, sort = sort).map { Kept(filter, it) }
        else ->
            shelf(Shelf.SAVED, Universe.MUSIC, setOfNotNull(filter.kind), sort).map {
                Kept(filter, it)
            }
    }

private fun LazyListScope.kept(items: List<Item>, filter: Filter, covers: Boolean, columns: Int) {
    when {
        items.isEmpty() ->
            nothing(Design.drawable.music_library) { stringResource(Res.string.library_empty) }
        filter == Filter.TRACKS -> tracks(items)
        covers -> cards(items, columns, { it.id.value }) { it, modifier -> ItemCard(it, modifier) }
        else ->
            items(items.size, { "row ${items[it].id.value}" }, { "row" }) { i ->
                val places = LocalActions.current.places
                ItemRow(items[i], { places.open(items[i]) })
            }
    }
}

private fun LazyListScope.playlists(lists: List<UserList>, covers: Boolean, columns: Int) {
    when {
        lists.isEmpty() ->
            nothing(Design.drawable.playlist) { stringResource(Res.string.playlists_empty) }
        covers -> cards(lists, columns, { it.id.value }) { it, modifier -> ListCard(it, modifier) }
        else -> items(lists.size, { "row ${lists[it].id.value}" }, { "row" }) { ListRow(lists[it]) }
    }
}

/** The order on the left. On the right, what goes with what is shown. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Order(
    filter: Filter,
    sort: Sort,
    onSort: (Sort) -> Unit,
    covers: Boolean,
    onCovers: (Boolean) -> Unit,
    items: List<Item>,
) {
    val actions = LocalActions.current
    Row(
        // The icon at the end is in line with the covers, not the room around it.
        Modifier.fillMaxWidth()
            .padding(start = pageMargin(), end = pageMargin() - 12.dp)
            .padding(vertical = 4.dp),
        Arrangement.SpaceBetween,
        Alignment.CenterVertically,
    ) {
        // The engine gives playlists in one order only.
        if (filter != Filter.PLAYLISTS) SortButton(filter, sort, onSort)
        else Box(Modifier.size(1.dp))
        Row {
            if (filter == Filter.TRACKS)
                Small(Design.drawable.shuffle, Res.string.shuffle) { actions.play(items, null) }
            else
                Small(
                    if (covers) Design.drawable.rows else Design.drawable.grid,
                    if (covers) Res.string.as_rows else Res.string.as_covers,
                ) {
                    onCovers(!covers)
                }
            if (filter == Filter.PLAYLISTS)
                Box {
                    var open by remember { mutableStateOf<Open?>(null) }
                    Small(Design.drawable.add, Res.string.new_playlist) { open = Open.NEW }
                    ToList({ it(emptyList()) }, open) { open = it }
                }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SortButton(filter: Filter, sort: Sort, onSort: (Sort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // A person has no other creator than itself.
    val sorts = if (filter == Filter.ARTISTS) listOf(Sort.ADDED, Sort.TITLE) else Sort.entries
    Box {
        TextButton(
            { open = true },
            Controls.button(),
            contentPadding = PaddingValues(start = 0.dp, end = 8.dp),
        ) {
            Text(stringResource(sort.title(filter)), color = MaterialTheme.colorScheme.onSurface)
            Icon(
                painterResource(Design.drawable.open),
                null,
                Modifier.padding(start = 4.dp).size(20.dp),
                MaterialTheme.colorScheme.onSurface,
            )
        }
        if (open)
            Choices(
                listOf(
                    sorts.map {
                        Choice(stringResource(it.title(filter)), chosen = it == sort) { onSort(it) }
                    },
                ),
                { open = false },
                stringResource(Res.string.sort_by),
            )
    }
}

private fun Sort.title(filter: Filter) =
    when (this) {
        Sort.ADDED -> Res.string.sort_added
        Sort.TITLE -> Res.string.sort_title
        Sort.CREATOR -> Res.string.sort_creator
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Small(icon: DrawableResource, name: StringResource, onClick: () -> Unit) =
    Named(stringResource(name), under = true) {
        IconButton(onClick, Controls.icon) { Icon(painterResource(icon), it) }
    }

private val DoorsWidth = 560.dp

/** The likes as a tall image, beside three joined doors. */
@Composable
private fun Doors() {
    val actions = LocalActions.current
    val liked by remember {
        actions.library.shelf(Shelf.LIKED, actions.places.universe, setOf(Kind.TRACK))
    }
        .collectAsState(null)
    val toLiked = { actions.places.open(Door.LIKED.page) }
    val others =
        @Composable { modifier: Modifier ->
            Column(modifier, Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                val doors = listOf(Door.OFFLINE, Door.HISTORY, Door.MOST_PLAYED)
                doors.forEachIndexed { i, door ->
                    DoorRow(door, i, doors.size) { actions.places.open(door.page) }
                }
            }
        }
    val place = Modifier.margin().widthIn(max = DoorsWidth)
    // Side by side, large text would be cut in the middle of its words.
    if (LocalDensity.current.fontScale > 1.3f)
        Column(place, Arrangement.spacedBy(8.dp)) {
            Liked(liked, Modifier.fillMaxWidth().heightIn(min = 160.dp), toLiked)
            others(Modifier)
        }
    else
        Row(place.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Liked(liked, Modifier.weight(0.43f).fillMaxHeight(), toLiked)
            others(Modifier.weight(0.57f))
        }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DoorRow(door: Door, index: Int, count: Int, onClick: () -> Unit) =
    SegmentedListItem(
        onClick,
        ListItemDefaults.segmentedShapes(index, count),
        Modifier.fillMaxWidth(),
        leadingContent = { Icon(painterResource(door.icon), null) },
        colors = blockColors(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 22.dp),
    ) {
        Text(
            stringResource(door.title),
            overflow = TextOverflow.Ellipsis,
            maxLines = 2,
            style = MaterialTheme.typography.titleSmall,
        )
    }

@Composable
private fun Liked(tracks: List<Item>?, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val image = tracks?.firstOrNull()?.cover
    Surface(
        onClick,
        modifier,
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer,
        contentColor = if (image == null) colors.onSurface else Color.White,
    ) {
        Box {
            if (image != null)
                Cover(
                    image,
                    MaterialTheme.shapes.large,
                    Modifier.matchParentSize().drawWithContent {
                        drawContent()
                        drawRect(Shade)
                    },
                )
            Surface(
                Modifier.padding(12.dp).size(40.dp),
                Controls.shape,
                colors.primary,
                colors.onPrimary,
            ) {
                Icon(painterResource(Design.drawable.heart_on), null, Modifier.padding(8.dp))
            }
            Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                Text(
                    stringResource(Door.LIKED.title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    tracks?.let { trackCount(it.size) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private val Shade =
    Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))
