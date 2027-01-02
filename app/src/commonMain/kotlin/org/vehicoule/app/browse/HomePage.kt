package org.vehicoule.app.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Folder
import org.vehicoule.api.FolderState
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Place
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.Apart
import org.vehicoule.app.lists.CoverRow
import org.vehicoule.app.lists.Door
import org.vehicoule.app.lists.Headline
import org.vehicoule.app.lists.ImagePage
import org.vehicoule.app.lists.ItemMenu
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.MoreButton
import org.vehicoule.app.lists.Open
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.by
import org.vehicoule.app.lists.grouped
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.playing
import org.vehicoule.app.lists.playingNow
import org.vehicoule.app.lists.rememberSeen
import org.vehicoule.app.lists.trackCount
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.first_reading
import org.vehicoule.app.res.folder_reading
import org.vehicoule.app.res.folder_scanning
import org.vehicoule.app.res.for_you
import org.vehicoule.app.res.home
import org.vehicoule.app.res.home_empty
import org.vehicoule.app.res.more
import org.vehicoule.app.res.resume
import org.vehicoule.app.res.suggestion
import org.vehicoule.app.settings.Alone
import org.vehicoule.app.settings.DoorsIn
import org.vehicoule.app.settings.MORE_PLUGINS
import org.vehicoule.app.shell.PageList
import org.vehicoule.app.shell.Tab
import org.vehicoule.app.shell.UnderBar
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.blockColors
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.onRightClick
import org.vehicoule.design.SmoothCornerShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.music

/** "What do I play?": one suggestion, what was played last, then what the plugins bring. */
@Composable
internal fun HomePage() {
    val actions = LocalActions.current
    val places = actions.places
    val suggested by
        rememberSeen("suggested") {
            actions.library.shelf(Shelf.SUGGESTED, Universe.MUSIC, setOf(Kind.ALBUM))
        }
    val played by
        rememberSeen("recent") {
            actions.library.shelf(Shelf.RECENT, Universe.MUSIC, setOf(Kind.TRACK))
        }
    val browsed = remember(actions, actions.turn) { actions.browse(Place.Home(Universe.MUSIC)) }

    // Suggestions change as one listens: the large one stays while the page does.
    var kept by rememberSaveable { mutableStateOf<String?>(null) }
    val first = suggested?.let { all -> all.find { it.id.value == kept } ?: all.firstOrNull() }
    SideEffect { if (first != null) kept = first.id.value }

    val folders by actions.library.folders.collectAsState()
    val known = suggested != null && played != null
    val empty = known && first == null && played.isNullOrEmpty()
    val reading = folders.filter { it.state == FolderState.SCANNING }
    // The very first time only: the folders are read again at each start.
    var filling by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(reading.isEmpty(), empty) {
        if (reading.isEmpty()) filling = false else if (empty) filling = true
    }

    val image = suggested == null || first != null
    val blocks: LazyListScope.() -> Unit = {
        if (filling && reading.isNotEmpty()) item("filling") { Filling(reading) }
        val last = played.orEmpty()
        val others = suggested.orEmpty().filter { it.id != first?.id }
        if (last.isNotEmpty()) {
            val top = if (image || filling) Apart else 0.dp
            heading("last", { stringResource(Res.string.resume) }, top) {
                if (last.size > DOORS) SeeAll { places.open(Door.HISTORY.page) }
            }
            item("doors") { Last(last) }
        }
        if (others.isNotEmpty()) {
            heading("others", { stringResource(Res.string.for_you) })
            item("others") { CoverRow(others) }
        }
        if (empty && browsed.nothingThere && !filling) {
            nothing(Design.drawable.music) { stringResource(Res.string.home_empty) }
            item("doors in") { DoorsIn { places.open(MORE_PLUGINS) } }
        }
        rowsOf(browsed, first = !image && !filling && last.isEmpty())
    }

    val page = "${Universe.MUSIC} ${Tab.HOME}"
    if (!image) {
        LaunchedEffect(page) { places.showImage(page, false) }
        return UnderBar { PageList(places, stringResource(Res.string.home), content = blocks) }
    }
    val details by
        // Another album does not start with the tracks of the one before.
        key(first?.id) {
            remember(actions, first) { first?.let { actions.library.details(it) } ?: emptyFlow() }
                .collectAsState(null)
        }
    val tracks = details?.content?.items.orEmpty()
    ImagePage(
        page,
        Headline(
            first?.title.orEmpty(),
            listOfNotNull(first?.cover),
            first?.by,
            null,
            Kind.ALBUM,
            over = if (first == null) null else stringResource(Res.string.suggestion),
            onOpen = first?.let { { places.open(it) } },
        ),
        playing(tracks, first),
        { on -> if (first != null) actions.toggle(first, tracks, on) },
        content = blocks,
    )
}

/** How far the first reading is. */
@Composable
private fun Filling(folders: List<Folder>) {
    val read = folders.sumOf { it.files }
    val found = folders.mapNotNull { it.found }.sum()
    ListItem(
        modifier = Modifier.block(),
        shapes = Alone.shapes,
        supportingContent = {
            Column(Modifier.padding(top = 8.dp), Arrangement.spacedBy(12.dp)) {
                if (found > 0)
                    LinearProgressIndicator(
                        { (read.toFloat() / found).coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().clearAndSetSemantics {},
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                    )
                Text(stringResource(Res.string.first_reading))
            }
        },
        colors = blockColors(),
    ) {
        Text(
            if (found == 0) stringResource(Res.string.folder_scanning)
            else stringResource(Res.string.folder_reading, grouped(read), trackCount(found)),
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

private const val DOORS = 4

/** The last tracks as joined grey doors, two in a line: a touch plays from there. */
@Composable
private fun Last(played: List<Item>) {
    val actions = LocalActions.current
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    val shown = played.take(DOORS)
    Column(
        Modifier.margin(),
        Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        shown.chunked(columns).forEachIndexed { line, items ->
            Row(
                Modifier.height(IntrinsicSize.Min),
                Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                items.forEachIndexed { i, item ->
                    val at = line * columns + i
                    LastDoor(
                        item,
                        corners(at, shown.size, columns),
                        { actions.play(played, at) },
                        Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                repeat(columns - items.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LastDoor(item: Item, shape: Shape, onClick: () -> Unit, modifier: Modifier) {
    val actions = LocalActions.current
    val colors = MaterialTheme.colorScheme
    val there = item.id !in actions.marks.unavailable
    val current = actions.now?.shows(item.id) == true
    var open by remember { mutableStateOf<Open?>(null) }
    SegmentedListItem(
        onClick,
        ListItemDefaults.shapes(shape),
        modifier.onRightClick { open = Open.MENU }.playingNow(current),
        enabled = there,
        leadingContent = {
            Cover(item.cover, MaterialTheme.shapes.medium, Modifier.size(48.dp))
        },
        // One that is off takes no long press: its menu still has to open.
        trailingContent = if (there) null else ({ MoreButton { open = Open.MENU } }),
        onLongClick = { open = Open.MENU },
        onLongClickLabel = stringResource(Res.string.more),
        colors =
            if (current)
                ListItemDefaults.segmentedColors(
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                )
            else blockColors(),
        contentPadding = PaddingValues(8.dp),
    ) {
        Text(
            item.title,
            overflow = TextOverflow.Ellipsis,
            maxLines = 2,
            style = MaterialTheme.typography.titleSmall,
        )
        ItemMenu(item, open, { open = it })
    }
}

/** Round where the block ends, tight where two of them meet. */
@Composable
private fun corners(at: Int, count: Int, columns: Int): Shape {
    val large = MaterialTheme.shapes.large.topStart
    val small = MaterialTheme.shapes.extraSmall.topStart
    val first = at % columns == 0
    val last = at % columns == columns - 1 || at == count - 1
    val top = at < columns
    val bottom = at + columns >= count
    return SmoothCornerShape(
        if (top && first) large else small,
        if (top && last) large else small,
        if (bottom && last) large else small,
        if (bottom && first) large else small,
    )
}
