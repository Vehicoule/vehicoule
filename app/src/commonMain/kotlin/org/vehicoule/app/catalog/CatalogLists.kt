package org.vehicoule.app.catalog

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.artists
import org.vehicoule.app.res.books
import org.vehicoule.app.res.downloaded
import org.vehicoule.app.res.like
import org.vehicoule.app.res.liked
import org.vehicoule.app.res.more
import org.vehicoule.app.res.music
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.remove
import org.vehicoule.app.res.sample_put_back
import org.vehicoule.app.res.tracks
import org.vehicoule.app.res.video
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.books
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.downloaded
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.more
import org.vehicoule.design.res.music
import org.vehicoule.design.res.video

private class Track(
    val cover: String,
    val title: String,
    val creator: String,
    val time: String,
    val downloaded: Boolean = false,
    val within: Boolean = true,
)

private val tracks =
    listOf(
        Track("night", "Lucifer", "Boogie Belgique", "5:08"),
        Track("berry", "Black Train", "Boogie Belgique", "5:10", downloaded = true),
        Track(
            "snail",
            "A Title So Long That No Phone Could Ever Show It on One Line",
            "An Orchestra Whose Name Is Just as Long as Its Titles",
            "3:20",
        ),
        Track("red", "Balancing Act", "Underscore Orkestra", "3:02", within = false),
    )

private val covers = listOf("berry", "yates", "sunday", "zero", "aydio", "red", "neo", "blue")

/** Read whole then decoded at the size shown, like the covers of the app. */
@Composable
internal fun Cover(name: String, modifier: Modifier = Modifier) {
    val bytes by
        produceState<ByteArray?>(null, name) { value = Res.readBytes("files/covers/$name.jpg") }
    val context = LocalPlatformContext.current
    AsyncImage(
        remember(bytes) {
            ImageRequest.Builder(context).data(bytes).memoryCacheKey("sample $name").build()
        },
        contentDescription = null,
        modifier,
        contentScale = ContentScale.Crop,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.groups() {
    sample("ToggleButton, connectedButtonShapes: icons") {
        Connected(
            listOf(Res.string.music, Res.string.video, Res.string.books),
            listOf(Design.drawable.music, Design.drawable.video, Design.drawable.books),
        )
    }
    sample("ToggleButton, connectedButtonShapes: words") {
        Connected(
            listOf(Res.string.albums, Res.string.tracks, Res.string.playlists, Res.string.artists),
        )
    }
    sample("FilterChip") {
        var chosen by rememberSaveable { mutableIntStateOf(0) }
        val names =
            listOf(stringResource(Res.string.downloaded), stringResource(Res.string.liked)) +
                listOf("Jazz", "Swing", "Trip-hop", "Ambient", "Folk")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(names) { i, name ->
                FilterChip(chosen == i, { chosen = i }, { Text(name) }, FilterChipDefaults.shapes())
            }
        }
    }
}

/** The official way to join buttons. With icons, only the chosen one shows its word. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Connected(names: List<StringResource>, icons: List<DrawableResource> = emptyList()) {
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    // Equal parts of the width, unless large text would not fit: the group then scrolls.
    val equal = icons.isEmpty() && LocalDensity.current.fontScale <= 1.3f
    val scroll = if (equal) Modifier else Modifier.horizontalScroll(rememberScrollState())
    Row(
        scroll.widthIn(max = 560.dp).fillMaxWidth(),
        Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        names.forEachIndexed { i, name ->
            val text = stringResource(name)
            ToggleButton(
                i == chosen,
                { chosen = i },
                if (equal) Modifier.weight(1f) else Modifier,
                shapes = connectedShapes(i, names.size),
                contentPadding = PaddingValues(horizontal = if (equal) 4.dp else 14.dp),
            ) {
                icons.getOrNull(i)?.let {
                    Icon(
                        painterResource(it),
                        if (i == chosen) null else text,
                        Modifier.size(ToggleButtonDefaults.IconSize),
                    )
                }
                if (icons.isEmpty() || i == chosen) {
                    Text(
                        text,
                        Modifier.padding(
                            start = if (icons.isEmpty()) 0.dp else ToggleButtonDefaults.IconSpacing,
                        ),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun connectedShapes(index: Int, count: Int) =
    when (index) {
        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
        count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.rows() {
    sample("SegmentedListItem") {
        Column {
            tracks.forEachIndexed { i, track -> Line(track, i, tracks.size, playing = i == 0) }
        }
    }
    sample("SegmentedListItem: 1, 2, 3") {
        Column { for (i in 0..2) Line(tracks[i], i, 3, number = i + 1) }
    }
    sample("SwipeToDismissBox") {
        var there by remember { mutableStateOf(true) }
        if (there) Swiped({ there = false }) { Line(tracks[1], 0, 1) }
        else
            TextButton({ there = true }, ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.sample_put_back))
            }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Line(
    track: Track,
    index: Int,
    count: Int,
    number: Int? = null,
    playing: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    // Not its `selected` version: a screen reader would call the row a radio button.
    SegmentedListItem(
        onClick = {},
        shapes =
            if (playing) ListItemDefaults.shapes(MaterialTheme.shapes.large)
            else ListItemDefaults.segmentedShapes(index, count),
        modifier =
            Modifier.padding(bottom = ListItemDefaults.SegmentedGap).semantics {
                selected = playing
            },
        enabled = track.within,
        leadingContent = {
            if (number == null)
                Cover(track.cover, Modifier.size(48.dp).clip(MaterialTheme.shapes.medium))
            else
                Text(
                    "$number",
                    Modifier.widthIn(min = 24.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleSmall,
                )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(track.time)
                var liked by rememberSaveable { mutableStateOf(track.downloaded) }
                Heart(liked, if (playing) LocalContentColor.current else colors.onSurface) {
                    liked = it
                }
                IconButton({}, IconButtonDefaults.shapes()) {
                    Icon(painterResource(Design.drawable.more), stringResource(Res.string.more))
                }
            }
        },
        supportingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.downloaded) {
                    Icon(
                        painterResource(Design.drawable.downloaded),
                        stringResource(Res.string.downloaded),
                        Modifier.padding(end = 4.dp).size(16.dp),
                    )
                }
                Text(track.creator, overflow = TextOverflow.Ellipsis, maxLines = 1)
            }
        },
        colors =
            if (playing)
                ListItemDefaults.segmentedColors(
                    containerColor = colors.secondaryContainer,
                    contentColor = colors.onSecondaryContainer,
                    trailingContentColor = colors.onSecondaryContainer,
                    supportingContentColor = colors.outlineVariant,
                )
            else ListItemDefaults.segmentedColors(),
        contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
    ) {
        Text(
            track.title,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Heart(liked: Boolean, on: Color, onChange: (Boolean) -> Unit) =
    IconToggleButton(
        liked,
        onChange,
        IconButtonDefaults.toggleableShapes(),
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContentColor = on),
    ) {
        Icon(
            painterResource(if (liked) Design.drawable.heart_on else Design.drawable.heart),
            stringResource(Res.string.like),
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Swiped(onRemove: () -> Unit, content: @Composable () -> Unit) =
    SwipeToDismissBox(
        rememberSwipeToDismissBoxState(),
        backgroundContent = {
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), Alignment.CenterEnd) {
                Icon(painterResource(Design.drawable.delete), stringResource(Res.string.remove))
            }
        },
        enableDismissFromStartToEnd = false,
        onDismiss = { onRemove() },
    ) {
        content()
    }

@OptIn(ExperimentalMaterial3Api::class)
internal fun LazyListScope.images() {
    sample("LazyRow") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(covers) { i, cover ->
                Column(Modifier.width(144.dp)) {
                    Cover(cover, Modifier.size(144.dp).clip(MaterialTheme.shapes.large))
                    val track = tracks[i % tracks.size]
                    Text(
                        track.title,
                        Modifier.padding(top = 8.dp),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        track.creator,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
    sample("HorizontalMultiBrowseCarousel") {
        HorizontalMultiBrowseCarousel(
            rememberCarouselState { covers.size },
            preferredItemWidth = 200.dp,
            Modifier.fillMaxWidth().height(200.dp),
            itemSpacing = 8.dp,
        ) { i ->
            Cover(covers[i], Modifier.fillMaxSize().maskClip(MaterialTheme.shapes.extraLarge))
        }
    }
}
