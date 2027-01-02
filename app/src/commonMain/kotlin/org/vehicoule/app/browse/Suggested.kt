package org.vehicoule.app.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.carousel.CarouselItemScope
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Cover
import org.vehicoule.api.Kind
import org.vehicoule.api.Reason
import org.vehicoule.api.Suggestion
import org.vehicoule.api.Suggestions
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.Action
import org.vehicoule.app.lists.ActionGroup
import org.vehicoule.app.lists.CoverRow
import org.vehicoule.app.lists.DetailPage
import org.vehicoule.app.lists.Headline
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.Open
import org.vehicoule.app.lists.SUGGESTED
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.TracksMenu
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.playing
import org.vehicoule.app.lists.rememberSeen
import org.vehicoule.app.lists.rememberToday
import org.vehicoule.app.lists.startOf
import org.vehicoule.app.lists.trackCount
import org.vehicoule.app.lists.tracks
import org.vehicoule.app.lists.wholeLength
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.pictures.TileShade
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.added_lately
import org.vehicoule.app.res.added_lately_why
import org.vehicoule.app.res.forgotten
import org.vehicoule.app.res.forgotten_album
import org.vehicoule.app.res.forgotten_why
import org.vehicoule.app.res.liked_tracks
import org.vehicoule.app.res.listen_now
import org.vehicoule.app.res.listen_now_why
import org.vehicoule.app.res.mix_decade
import org.vehicoule.app.res.mix_person
import org.vehicoule.app.res.mix_why
import org.vehicoule.app.res.mixes
import org.vehicoule.app.res.mixes_why
import org.vehicoule.app.res.never_played
import org.vehicoule.app.res.never_played_album
import org.vehicoule.app.res.nothing_here
import org.vehicoule.app.res.played_often
import org.vehicoule.app.res.same_people
import org.vehicoule.app.res.same_people_why
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.res.your_artists
import org.vehicoule.app.res.your_artists_why
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.music
import org.vehicoule.design.res.playlist_add
import org.vehicoule.design.res.shuffle

/** What the library puts forward today. Null until it is known. */
@Composable
internal fun rememberSuggestions(): Suggestions? {
    val library = LocalActions.current.library
    val day = rememberToday()
    // What was there stays until the new day is known.
    return rememberSeen("suggestions", turn = day.toInt()) {
            library.suggestions(Universe.MUSIC, startOf(day))
        }
        .value
}

private val Suggestion.page
    get() = "$SUGGESTED$reason ${from?.id?.value ?: decade ?: ""}"

@Composable
private fun Suggestion.title() =
    when (reason) {
        Reason.PERSON -> stringResource(Res.string.mix_person, from?.title.orEmpty())
        Reason.DECADE -> stringResource(Res.string.mix_decade, "$decade")
        Reason.LIKED -> stringResource(Res.string.liked_tracks)
        Reason.NEVER_PLAYED -> stringResource(Res.string.never_played)
        Reason.SAME_PEOPLE -> stringResource(Res.string.same_people, from?.title.orEmpty())
        Reason.NOW -> stringResource(Res.string.listen_now)
        Reason.PEOPLE -> stringResource(Res.string.your_artists)
        Reason.ADDED -> stringResource(Res.string.added_lately)
        Reason.FORGOTTEN -> stringResource(Res.string.forgotten)
        Reason.OFTEN -> stringResource(Res.string.played_often)
    }

/** Why it is there. */
@Composable
private fun Suggestion.why() =
    stringResource(
        when (reason) {
            Reason.SAME_PEOPLE -> Res.string.same_people_why
            Reason.NOW -> Res.string.listen_now_why
            Reason.PEOPLE -> Res.string.your_artists_why
            Reason.ADDED -> Res.string.added_lately_why
            Reason.FORGOTTEN -> Res.string.forgotten_why
            else -> Res.string.mix_why
        },
    )

/** Why this album, under its name. */
@Composable
internal fun whyAlbum(reason: Reason) =
    stringResource(
        when (reason) {
            Reason.FORGOTTEN -> Res.string.forgotten_album
            Reason.OFTEN -> Res.string.played_often
            else -> Res.string.never_played_album
        },
    )

internal fun LazyListScope.mixes(all: List<Suggestion>) {
    if (all.isEmpty()) return
    heading(
        "mixes",
        { stringResource(Res.string.mixes) },
        why = { stringResource(Res.string.mixes_why) },
    )
    item("mixes") { Mixes(all) }
}

/** Four of its tracks, or covers. */
internal fun LazyListScope.suggested(row: Suggestion) {
    val key = row.reason.name
    val lines = row.items.all { it.kind == Kind.TRACK }
    heading(key, { row.title() }, why = { row.why() }) {
        val places = LocalActions.current.places
        if (lines && row.items.size > LINES) SeeAll { places.open(row.page) }
    }
    if (lines) tracks(row.items.take(LINES), key = { "$key $it" }, all = row.items)
    else item(key, "covers") { CoverRow(row.items) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Mixes(all: List<Suggestion>) {
    // Two neighbours do not show the same image when there is another one.
    val covers =
        remember(all) {
            val used = mutableSetOf<Cover>()
            all.map { mix ->
                val own = mix.items.mapNotNull { it.cover }
                (own.find { it !in used } ?: own.firstOrNull())?.also { used += it }
            }
        }
    HorizontalMultiBrowseCarousel(
        rememberCarouselState { all.size },
        preferredItemWidth = 216.dp,
        // Larger text needs more room under it.
        Modifier.fillMaxWidth().height(196.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
        itemSpacing = 8.dp,
        contentPadding = PaddingValues(horizontal = pageMargin()),
    ) {
        MixCard(all[it], covers[it])
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CarouselItemScope.MixCard(mix: Suggestion, cover: Cover?) {
    val places = LocalActions.current.places
    val info = carouselItemDrawInfo
    Box(
        Modifier.fillMaxSize().maskClip(MaterialTheme.shapes.large).clickable(role = Role.Button) {
            places.open(mix.page)
        },
        Alignment.BottomStart,
    ) {
        Cover(
            cover,
            RectangleShape,
            Modifier.matchParentSize().drawWithContent {
                drawContent()
                drawRect(TileShade)
            },
        )
        Column(
            // A narrow card has no room for words: they go while it closes.
            Modifier.graphicsLayer {
                    translationX = info.maskRect.left
                    val room = info.maxSize * 0.3f
                    alpha = (1 - (info.maxSize - info.size) / room).coerceIn(0f, 1f)
                }
                .padding(16.dp),
        ) {
            Text(
                mix.title(),
                color = Color.White,
                overflow = TextOverflow.Ellipsis,
                maxLines = 2,
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                trackCount(mix.items.size),
                color = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** A mix, or the whole of a row: the same page as a playlist, that can become one. */
@Composable
internal fun SuggestedPage(opened: String, page: String) {
    val actions = LocalActions.current
    val suggestions = rememberSuggestions()
    // The next day does not change it while it is open.
    var known by remember { mutableStateOf<Suggestion?>(null) }
    val mix = known ?: suggestions?.let { all -> (all.mixes + all.rows).find { it.page == page } }
    LaunchedEffect(mix) { known = mix }
    if (mix == null) {
        LaunchedEffect(opened) { actions.places.showImage(opened, false) }
        return OpenedPage(actions.places, "") {
            if (suggestions == null) loading()
            else nothing(Design.drawable.music) { stringResource(Res.string.nothing_here) }
        }
    }
    var open by remember { mutableStateOf<Open?>(null) }
    DetailPage(
        opened,
        Headline(
            mix.title(),
            remember(mix) { mix.items.mapNotNull { it.cover }.distinct().take(4) },
            mix.why(),
            listOfNotNull(trackCount(mix.items.size), wholeLength(mix.items)).joinToString(),
            Kind.PLAYLIST,
        ),
        playing(mix.items),
        { actions.toggle(mix.items, it) },
        {
            Box {
                ActionGroup(
                    listOf(
                        Action(Design.drawable.shuffle, stringResource(Res.string.shuffle)) {
                            actions.play(mix.items, null)
                        },
                        Action(
                            Design.drawable.playlist_add,
                            stringResource(Res.string.add_to_playlist),
                        ) {
                            open = Open.LISTS
                        },
                    ),
                )
                TracksMenu(mix.items, open) { open = it }
            }
        },
        { menu, onOpen -> TracksMenu(mix.items, menu, onOpen) },
    ) {
        tracks(mix.items)
    }
}
