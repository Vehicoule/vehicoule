package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Row as ItemsRow
import org.vehicoule.api.personOf
import org.vehicoule.app.browse.Less
import org.vehicoule.app.browse.endOf
import org.vehicoule.app.browse.sourceRow
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.album_empty
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.artist
import org.vehicoule.app.res.artist_empty
import org.vehicoule.app.res.artists
import org.vehicoule.app.res.disc
import org.vehicoule.app.res.download
import org.vehicoule.app.res.downloaded
import org.vehicoule.app.res.edit_list
import org.vehicoule.app.res.like
import org.vehicoule.app.res.loading
import org.vehicoule.app.res.more
import org.vehicoule.app.res.nothing_here
import org.vehicoule.app.res.playlist_empty
import org.vehicoule.app.res.playlist_gone
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.see_all
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.res.top_tracks
import org.vehicoule.app.res.tracks
import org.vehicoule.app.res.your_playlist
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.Places
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.album
import org.vehicoule.design.res.download
import org.vehicoule.design.res.downloaded
import org.vehicoule.design.res.edit
import org.vehicoule.design.res.forward
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.more
import org.vehicoule.design.res.person
import org.vehicoule.design.res.playlist
import org.vehicoule.design.res.playlist_add
import org.vehicoule.design.res.shuffle

/** How many of the first tracks of a person are shown before all of them. */
private const val FIRST = 5

/** How long a heart waits for the library. */
private const val SAID = 3_000L

/** An album, or a person. */
@Composable
internal fun ItemPage(page: String, asked: Item) {
    val actions = LocalActions.current
    val places = actions.places
    val known = rememberDetails(asked)
    val details = known.details
    val item = details.item
    LaunchedEffect(details) { if (!details.loading) places.know(page, item) }
    val rest = rememberRest(item.id, details)
    val tracks = rest?.list?.items ?: details.content.items
    val person = item.kind == Kind.PERSON
    val shown = remember(tracks) { if (person) tracks.take(FIRST) else tracks }
    val discs = remember(tracks) { tracks.groupBy { it.group ?: 1 } }
    val goesOn = rest?.next != null
    val inside = item.takeIf { goesOn }
    // Before all of it is known, what is asked for waits.
    val all = { what: (List<Item>) -> Unit ->
        if (details.loading || details.missing != null || tracks.isEmpty() || goesOn)
            actions.with(item, what)
        else what(tracks)
    }
    val headline =
        Headline(
            item.title,
            listOfNotNull(item.cover),
            if (person) stringResource(Res.string.artist) else item.by,
            if (person) null else about(item, tracks),
            item.kind,
            item.creators.firstNotNullOfOrNull(item::personOf)?.let { { places.open(it) } },
            loading = details.loading,
        )
    // Here, and not with its button: that one goes when the list is scrolled.
    val heart = heartOf(item, partial = details.loading && item.cover == null)
    // Empty for good: everything answered.
    val playable = tracks.isNotEmpty() || goesOn || details.loading || details.problem != null
    val toAll = { places.open("$ALL${item.id.value}", item) }
    DetailPage(
        page,
        headline,
        playing(tracks, item),
        { on -> actions.toggle(item, tracks, on) },
        { ItemActions(item, heart, playable, all) },
        { open, onOpen -> ItemMenu(item, open, onOpen) },
        playable,
    ) {
        when {
            tracks.isNotEmpty() || goesOn -> {
                if (person)
                    heading("top", { tracksOf(tracks) }) {
                        if (tracks.size > FIRST || goesOn) SeeAll(toAll)
                    }
                // The same track may be there twice.
                if (person) tracks(shown, key = { "first $it" }, all = tracks, inside = inside)
                else discs(discs, inside)
            }
            // What comes, or why it does not, is said under what is there.
            playable || details.rows.isNotEmpty() -> {}
            else ->
                when (item.kind) {
                    Kind.PERSON ->
                        nothing(Design.drawable.person) { stringResource(Res.string.artist_empty) }
                    Kind.PLAYLIST ->
                        nothing(Design.drawable.playlist) {
                            stringResource(Res.string.nothing_here)
                        }
                    else ->
                        nothing(Design.drawable.album) { stringResource(Res.string.album_empty) }
                }
        }
        if (!person && rest != null && !details.loading) endOf(rest)
        for ((i, row) in details.rows.withIndex()) if (row.items.isNotEmpty())
            sourceRow("row $i", row)
        endOf(known)
    }
}

/** Only a source says which ones are popular. */
@Composable
private fun tracksOf(tracks: List<Item>) =
    stringResource(
        if (tracks.any { it.source != null }) Res.string.top_tracks else Res.string.tracks,
    )

/** What is known of an item, and a way to ask its sources for what is missing. */
private class KnownItem(val details: Details, val again: () -> Unit)

/** What the device knows comes first: it does not take the place of all that was there before. */
@Composable
private fun rememberDetails(item: Item): KnownItem {
    val actions = LocalActions.current
    var turn by remember(item.id) { mutableIntStateOf(0) }
    val seen by
        rememberSeen(
            // Other sources say something else.
            "details ${actions.turn} ${item.id.value}",
            { before, now -> now.after(before) },
            turn,
        ) {
            actions.library.details(item)
        }
    return KnownItem(seen ?: Details(item, loading = true)) { turn++ }
}

internal fun Details.after(before: Details): Details {
    val less = content.items.size < before.content.items.size || rows.size < before.rows.size
    return when {
        !less || (!loading && problem == null) -> this
        !loading -> before.copy(loading = false, problem = problem)
        // Asked again after a failure, it says that it is on its way.
        before.problem != null -> before.copy(loading = true, problem = null)
        else -> before
    }
}

/** All the tracks of a person. */
@Composable
internal fun AllTracks(places: Places, item: Item) {
    val known = rememberDetails(item)
    val details = known.details
    val rest = rememberRest(item.id, details)
    OpenedPage(places, item.title) {
        val tracks = rest?.list?.items ?: details.content.items
        tracks(tracks, key = { "$it" }, inside = item.takeIf { rest?.next != null })
        if (rest != null && !details.loading) endOf(rest)
        if (tracks.isEmpty() && !details.loading && details.problem == null)
            nothing(Design.drawable.person) { stringResource(Res.string.artist_empty) }
        endOf(known)
    }
}

/** The numbers start again on each disc, and what plays goes on with the next one. */
private fun LazyListScope.discs(discs: Map<Int, List<Item>>, whole: Item?) {
    val all = discs.values.flatten()
    var from = 0
    for ((disc, inside) in discs) {
        if (discs.size > 1) heading("disc $disc", { stringResource(Res.string.disc, disc) })
        tracks(inside, numbered = true, key = { "disc $disc $it" }, all, from, whole)
        from += inside.size
    }
}

/** Under what is there: more of it comes, or why it does not. */
private fun LazyListScope.endOf(known: KnownItem) {
    val problem = known.details.problem
    if (known.details.loading) loading()
    else if (problem != null) item("why") { Less(words(problem), again = known.again) }
}

@Composable
private fun about(item: Item, tracks: List<Item>) =
    listOfNotNull(
            item.year?.toString(),
            (item.count ?: tracks.size).takeIf { it > 0 }?.let { trackCount(it) },
            wholeLength(tracks),
        )
        .joinToString()

@Composable
internal fun wholeLength(tracks: List<Item>) =
    remember(tracks) { lasting(tracks) }?.let { length(it) }

private class Liking(val on: Boolean, val press: () -> Unit)

/**
 * Opened by its name alone, an item is liked at once and kept when its cover is known, or when the
 * page is left.
 */
@Composable
private fun heartOf(item: Item, partial: Boolean): Liking {
    val actions = LocalActions.current
    var wanted by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(item)
    val kept = item.id in actions.marks.liked
    val isKept by rememberUpdatedState(kept)
    if (wanted && partial)
        DisposableEffect(actions) { onDispose { if (wanted) actions.like(latest, true) } }
    else if (wanted)
        LaunchedEffect(Unit) {
            // The library takes a moment to say it, and never does when it could not be written.
            val _ = withTimeoutOrNull(SAID) { snapshotFlow { isKept }.first { it } }
            wanted = false
        }
    val on = wanted || kept
    return Liking(on) {
        if (partial && !kept) {
            wanted = !wanted
        } else {
            wanted = false
            actions.like(item, !on)
        }
    }
}

@Composable
private fun ItemActions(
    item: Item,
    heart: Liking,
    playable: Boolean,
    all: ((List<Item>) -> Unit) -> Unit,
) {
    val actions = LocalActions.current
    val person = item.kind == Kind.PERSON
    var open by remember { mutableStateOf<Open?>(null) }
    Box {
        ActionGroup(
            listOfNotNull(
                Action(
                    Design.drawable.shuffle,
                    stringResource(Res.string.shuffle),
                    enabled = playable,
                ) {
                    actions.shuffle(item)
                },
                Action(
                    if (heart.on) Design.drawable.heart_on else Design.drawable.heart,
                    stringResource(Res.string.like),
                    heart.on,
                    onClick = heart.press,
                ),
                Action(Design.drawable.playlist_add, stringResource(Res.string.add_to_playlist)) {
                        open = Open.LISTS
                    }
                    .takeIf { !person },
                deviceAction(item.id, { open = Open.MENU }) { actions.download(item) }
                    .takeIf { !person },
                moreAction { open = Open.MENU },
            ),
        )
        if (open == Open.MENU) ItemMenu(item, open, { open = it })
        else ToList(item.universe, all, open) { open = it }
    }
}

/** Once it is there, the [onMenu] is where it can be removed: never by one touch. */
@Composable
private fun deviceAction(id: ItemId, onMenu: () -> Unit, onDownload: () -> Unit): Action? {
    val actions = LocalActions.current
    return when {
        actions.inFolder(id) -> null
        id in actions.onDevice ->
            Action(
                Design.drawable.downloaded,
                stringResource(Res.string.downloaded),
                onClick = onMenu,
            )
        else ->
            Action(
                Design.drawable.download,
                stringResource(Res.string.download),
                onClick = onDownload,
            )
    }
}

/** All that a menu has. On a phone it is above the page already. */
@Composable
internal fun moreAction(onClick: () -> Unit) =
    Action(Design.drawable.more, stringResource(Res.string.more), onClick = onClick).takeIf {
        LocalFrame.current.wide
    }

/** A playlist of the user: the same page as an album. */
@Composable
internal fun ListPage(page: String, id: ItemId) {
    val actions = LocalActions.current
    val shown = rememberUserList(id)
    val list = shown.list ?: return NoList(page, loading = !shown.gone)
    // Read once, here: the list below would be of another moment than its tracks.
    val entries = rememberSeen("entries ${id.value}") { actions.library.entries(id) }.value
    val tracks = remember(entries) { entries.orEmpty().map { it.item } }
    // Not while it is read: nothing blinks.
    val playable = entries?.isEmpty() != true
    var open by remember { mutableStateOf<Open?>(null) }
    val headline =
        Headline(
            list.title,
            list.covers,
            stringResource(Res.string.your_playlist),
            listOfNotNull(
                    trackCount(list.count),
                    wholeLength(tracks),
                )
                .joinToString(),
            Kind.PLAYLIST,
        )
    DetailPage(
        page,
        headline,
        playing(tracks),
        { actions.toggle(tracks, it) },
        {
            Box {
                ActionGroup(
                    listOfNotNull(
                        Action(
                            Design.drawable.shuffle,
                            stringResource(Res.string.shuffle),
                            enabled = playable,
                        ) {
                            actions.play(tracks, null)
                        },
                        Action(Design.drawable.edit, stringResource(Res.string.edit_list)) {
                            actions.places.open(EDIT + id.value)
                        },
                        deviceAction(id, { open = Open.MENU }) { actions.download(list) },
                        moreAction { open = Open.MENU },
                    ),
                )
                ListMenu(list, open) { open = it }
            }
        },
        { menu, onOpen -> ListMenu(list, menu, onOpen) },
        playable,
    ) {
        val all = entries ?: return@DetailPage loading()
        if (all.isEmpty())
            nothing(Design.drawable.playlist) { stringResource(Res.string.playlist_empty) }
        // The same track may be there twice: its place is what tells them apart.
        else
            tracks(tracks, key = { all[it].id.value }) {
                actions.takeOut(id, all[it], all.drop(it + 1))
            }
    }
}

/** A playlist before it is read, or that is not there any more. */
@Composable
private fun NoList(page: String, loading: Boolean) {
    val places = LocalActions.current.places
    // The same page, still empty: it does not change shape when the list comes.
    if (loading)
        return DetailPage(
            page,
            Headline("", emptyList(), null, null, Kind.PLAYLIST),
            playing = false,
            {},
            {},
            { _, _ -> },
        ) {
            loading()
        }
    LaunchedEffect(page) { places.showImage(page, false) }
    OpenedPage(places, stringResource(Res.string.playlists)) {
        nothing(Design.drawable.playlist) { stringResource(Res.string.playlist_gone) }
    }
}

/** Between a part of a page and the title of the next one. */
internal val Apart = 28.dp

/** A title over a part of a page. */
internal fun LazyListScope.heading(
    key: String,
    title: @Composable () -> String,
    /** From what comes before. The first one of a page has the room of its title already. */
    top: Dp = Apart,
    /** Under it, why this part is there. */
    why: @Composable (() -> String)? = null,
    end: @Composable () -> Unit = {},
) =
    item("heading $key") {
        Row(
            Modifier.fillMaxWidth()
                // An icon at the end is in line with the rest, not the room around it.
                .padding(start = pageMargin(), end = pageMargin() - 12.dp)
                .padding(top = top, bottom = 8.dp),
            Arrangement.SpaceBetween,
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title(),
                    Modifier.semantics { heading() },
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (why != null)
                    Text(
                        why(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
            }
            end()
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SeeAll(onClick: () -> Unit) =
    Named(stringResource(Res.string.see_all), under = true) { name ->
        IconButton(onClick, Controls.icon) {
            Icon(painterResource(Design.drawable.forward), name)
        }
    }

/** A row is named after what it holds when the source gave it no title. */
@Composable
internal fun ItemsRow.name() = title.ifEmpty {
    stringResource(
        when (items.first().kind) {
            Kind.TRACK -> Res.string.tracks
            Kind.PERSON -> Res.string.artists
            Kind.PLAYLIST -> Res.string.playlists
            else -> Res.string.albums
        },
    )
}

/** Covers that go on beyond the edge of the page. */
@Composable
internal fun CoverRow(items: List<Item>, width: Dp = 144.dp) {
    // A source may give the same one twice.
    val once = remember(items) { items.distinctBy { it.id } }
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = pageMargin()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(once, { it.id.value }) { ItemCard(it, Modifier.width(width)) }
    }
}

internal fun LazyListScope.loading() = item("loading") { Loading() }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Loading() {
    // Most of it is there at once: nothing blinks for so little.
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        late = true
    }
    Box(Modifier.fillMaxWidth().padding(72.dp).height(48.dp), Alignment.Center) {
        if (late) {
            val what = stringResource(Res.string.loading)
            LoadingIndicator(
                Modifier.semantics {
                    contentDescription = what
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
    }
}

internal const val ALL = "all "
