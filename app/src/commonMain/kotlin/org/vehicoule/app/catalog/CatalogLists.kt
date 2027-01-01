package org.vehicoule.app.catalog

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.lists.Action
import org.vehicoule.app.lists.ActionGroup
import org.vehicoule.app.lists.Connected
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.artists
import org.vehicoule.app.res.books
import org.vehicoule.app.res.download
import org.vehicoule.app.res.downloaded
import org.vehicoule.app.res.like
import org.vehicoule.app.res.liked
import org.vehicoule.app.res.more
import org.vehicoule.app.res.music
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.remove
import org.vehicoule.app.res.sample_put_back
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.res.tracks
import org.vehicoule.app.res.video
import org.vehicoule.design.Controls
import org.vehicoule.design.Cover
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.books
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.download
import org.vehicoule.design.res.downloaded
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.more
import org.vehicoule.design.res.music
import org.vehicoule.design.res.playlist_add
import org.vehicoule.design.res.shuffle
import org.vehicoule.design.res.video
import org.vehicoule.design.trim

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

private val read = mutableMapOf<String, ImageBitmap>()

/** Each file once. The covers of the app come from its engine and are read by Coil. */
@Composable
internal fun picture(name: String): ImageBitmap? {
    val image by
        produceState(read[name], name) {
            value =
                read[name]
                    ?: withContext(Dispatchers.Default) {
                            Res.readBytes("files/covers/$name.jpg").decodeToImageBitmap()
                        }
                        .also { read[name] = it }
        }
    return image
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.groups() {
    sample("ToggleButton: icons") {
        Chosen(
            listOf(Res.string.music, Res.string.video, Res.string.books),
            listOf(Design.drawable.music, Design.drawable.video, Design.drawable.books),
        )
    }
    sample("ToggleButton: words") {
        Chosen(
            listOf(Res.string.albums, Res.string.tracks, Res.string.playlists, Res.string.artists),
        )
    }
    sample("ButtonGroup") { Actions() }
    sample("FilterChip") {
        var chosen by rememberSaveable { mutableIntStateOf(0) }
        val names =
            listOf(stringResource(Res.string.downloaded), stringResource(Res.string.liked)) +
                listOf("Jazz", "Swing", "Trip-hop", "Ambient", "Folk")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(names) { i, name ->
                FilterChip(chosen == i, { chosen = i }, { Text(name) }, Controls.chip)
            }
        }
    }
}

@Composable
private fun Actions() =
    ActionGroup(
        listOf(
            Action(Design.drawable.shuffle, stringResource(Res.string.shuffle)) {},
            Action(Design.drawable.heart, stringResource(Res.string.like)) {},
            Action(Design.drawable.playlist_add, stringResource(Res.string.add_to_playlist)) {},
            Action(Design.drawable.download, stringResource(Res.string.download)) {},
        ),
    )

@Composable
private fun Chosen(names: List<StringResource>, icons: List<DrawableResource> = emptyList()) {
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    Connected(names, chosen, { chosen = it }, icons = icons)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun LazyListScope.rows() {
    sample("SegmentedListItem") {
        Column {
            tracks.forEachIndexed { i, track -> Line(track, playing = i == 0) }
        }
    }
    sample("SegmentedListItem: 1, 2, 3") {
        Column { for (i in 0..2) Line(tracks[i], number = i + 1) }
    }
    sample("SwipeToDismissBox", Mark.M3) {
        var there by remember { mutableStateOf(true) }
        if (there)
            Swiped({ there = false }) {
                Line(tracks[1], ground = MaterialTheme.colorScheme.surface)
            }
        else
            TextButton({ there = true }, Controls.button()) {
                Text(stringResource(Res.string.sample_put_back))
            }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Line(
    track: Track,
    number: Int? = null,
    playing: Boolean = false,
    // Nothing behind a row that rests on the page: the page is already there.
    ground: Color = Color.Transparent,
) {
    val colors = MaterialTheme.colorScheme
    // Not its `selected` version: a screen reader would call the row a radio button.
    SegmentedListItem(
        onClick = {},
        shapes =
            // Its corners are trimmed below: the component would cut them again on each frame.
            if (playing)
                ListItemDefaults.shapes(
                    RectangleShape,
                    pressedShape = RectangleShape,
                    focusedShape = RectangleShape,
                    hoveredShape = RectangleShape,
                )
            else ListItemDefaults.shapes(),
        modifier =
            Modifier.padding(bottom = ListItemDefaults.SegmentedGap)
                .then(
                    if (playing) Modifier.trim(MaterialTheme.shapes.large, colors.surface)
                    else Modifier,
                )
                .semantics { selected = playing },
        enabled = track.within,
        leadingContent = {
            if (number == null)
                Cover(picture(track.cover), MaterialTheme.shapes.medium, Modifier.size(48.dp))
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
                IconButton({}, Controls.icon) {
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
            else ListItemDefaults.segmentedColors(containerColor = ground),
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
        Controls.toggle,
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
    sample("LazyRow", mark = null) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(covers) { i, cover ->
                Column(Modifier.width(144.dp)) {
                    Cover(picture(cover), MaterialTheme.shapes.large, Modifier.size(144.dp))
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
    sample("HorizontalMultiBrowseCarousel", Mark.M3) {
        HorizontalMultiBrowseCarousel(
            rememberCarouselState { covers.size },
            preferredItemWidth = 200.dp,
            Modifier.fillMaxWidth().height(200.dp),
            itemSpacing = 8.dp,
        ) { i ->
            Cover(
                picture(covers[i]),
                RectangleShape,
                Modifier.fillMaxSize().maskClip(MaterialTheme.shapes.extraLarge),
            )
        }
    }
}
