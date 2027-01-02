package org.vehicoule.app.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Ability
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.lists.Apart
import org.vehicoule.app.lists.BarHeight
import org.vehicoule.app.lists.ItemRow
import org.vehicoule.app.lists.ListRow
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.loading
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.albums
import org.vehicoule.app.res.all
import org.vehicoule.app.res.artists
import org.vehicoule.app.res.ask_sources
import org.vehicoule.app.res.books_later
import org.vehicoule.app.res.clear
import org.vehicoule.app.res.from_sources
import org.vehicoule.app.res.history_empty
import org.vehicoule.app.res.played_lately
import org.vehicoule.app.res.playlists
import org.vehicoule.app.res.search_hint
import org.vehicoule.app.res.search_nothing
import org.vehicoule.app.res.tracks
import org.vehicoule.app.res.video_later
import org.vehicoule.app.res.yours
import org.vehicoule.app.shell.BackButton
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.PageList
import org.vehicoule.app.shell.icon
import org.vehicoule.app.shell.nothing
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.app.shell.rowMargin
import org.vehicoule.app.shell.sheet
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.close
import org.vehicoule.design.res.history
import org.vehicoule.design.res.search

/** What the library has as one types, then what the sources have once they are asked. */
@Composable
internal fun SearchPage(page: String, universe: Universe) {
    val actions = LocalActions.current
    val places = actions.places
    val frame = LocalFrame.current
    val search = actions.search(page)
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    val sources = sourcesFor(universe)
    val played by
        remember(actions) { actions.library.shelf(Shelf.RECENT, universe, setOf(Kind.TRACK)) }
            .collectAsState(null)
    if (universe == Universe.MUSIC) LaunchedEffect(search) { search.follow() }
    LaunchedEffect(search) {
        // Other answers are read from the first one. Coming back to the page moves nothing.
        snapshotFlow { search.words to search.asked }
            .drop(1)
            .collect { list.requestScrollToItem(0) }
    }
    if (!frame.wide)
        LaunchedEffect(list) {
            // The keyboard leaves its place to what one looks at.
            snapshotFlow { list.isScrollInProgress }.filter { it }.collect { focus.clearFocus() }
        }
    val content: LazyListScope.() -> Unit = {
        // Always first, or the page would follow the row that was there.
        item("top") {}
        when {
            universe != Universe.MUSIC ->
                nothing(universe.icon) {
                    stringResource(
                        if (universe == Universe.VIDEO) Res.string.video_later
                        else Res.string.books_later,
                    )
                }
            search.empty -> played?.let { lately(it) }
            search.asked != null -> answers(search)
            else -> typed(search, sources)
        }
    }
    if (frame.wide) return PageList(places, null, list = list, content = content)
    Column(Modifier.background(MaterialTheme.colorScheme.surfaceDim)) {
        Row(
            // The official field is as tall as the bar would be: some grey stays around it.
            Modifier.statusBarsPadding()
                .padding(top = frame.bar, end = 12.dp)
                .heightIn(BarHeight)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton { places.close() }
            SearchField(search, Modifier.weight(1f))
        }
        Box(Modifier.weight(1f).sheet()) { PageList(places, null, list = list, content = content) }
    }
}

/** Whether a source can be asked. Without one, Enter leaves what the library has as it is. */
@Composable
private fun sourcesFor(universe: Universe): Boolean {
    val able by LocalActions.current.abilities.collectAsState()
    return universe == Universe.MUSIC && Ability.SEARCH in able[universe].orEmpty()
}

/** The official field, in ink. The page under it is what an official bar opens. */
@Composable
internal fun SearchField(search: Search, modifier: Modifier) {
    val density = LocalDensity.current
    // The bar of a computer has one height: larger words would be cut in it.
    val scale = if (LocalFrame.current.wide) density.fontScale.coerceAtMost(1.3f) else null
    CompositionLocalProvider(
        LocalDensity provides if (scale == null) density else Density(density.density, scale),
    ) {
        Field(search, modifier)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Field(search: Search, modifier: Modifier) {
    val places = LocalActions.current.places
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val wide = LocalFrame.current.wide
    val sources = sourcesFor(search.universe)
    val blank by remember(search) { derivedStateOf { search.field.text.isEmpty() } }
    val seeks = places.seeks
    LaunchedEffect(search, seeks) {
        // Coming back to what was found does not open the keyboard over it.
        if (search.words.isNotEmpty() && !places.seeking) return@LaunchedEffect
        places.seeking = false
        requester.requestFocus()
        search.field.edit { selectAll() }
    }
    val colors = MaterialTheme.colorScheme
    val quiet = colors.onPrimary.copy(alpha = 0.7f)
    val style = MaterialTheme.typography.bodyLarge
    // The official height. Left alone, the empty field is a little taller: the page would move.
    val height = with(LocalDensity.current) { 32.dp + style.lineHeight.toDp() }
    SearchBarDefaults.InputField(
        search.field,
        rememberSearchBarState(SearchBarValue.Expanded),
        {
            if (sources) search.submit()
            // The words stay under the cursor of a computer, which has no keyboard to close.
            if (!wide) focus.clearFocus()
        },
        modifier.height(height.coerceAtLeast(56.dp)).focusRequester(requester),
        textStyle = style,
        placeholder = {
            Text(
                stringResource(Res.string.search_hint),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
        },
        leadingIcon = { Icon(painterResource(Design.drawable.search), null) },
        trailingIcon =
            if (blank) null
            else {
                {
                    Named(stringResource(Res.string.clear), under = true) { name ->
                        IconButton(
                            {
                                search.field.clearText()
                                requester.requestFocus()
                            },
                            Controls.icon,
                        ) {
                            Icon(painterResource(Design.drawable.close), name)
                        }
                    }
                }
            },
        shape = Controls.shape,
        colors =
            SearchBarDefaults.inputFieldColors(
                focusedTextColor = colors.onPrimary,
                unfocusedTextColor = colors.onPrimary,
                cursorColor = colors.onPrimary,
                focusedLeadingIconColor = colors.onPrimary,
                unfocusedLeadingIconColor = colors.onPrimary,
                focusedTrailingIconColor = colors.onPrimary,
                unfocusedTrailingIconColor = colors.onPrimary,
                focusedPlaceholderColor = quiet,
                unfocusedPlaceholderColor = quiet,
                focusedContainerColor = colors.primary,
                unfocusedContainerColor = colors.primary,
            ),
    )
}

private fun LazyListScope.lately(played: List<Item>) {
    if (played.isEmpty())
        return nothing(Design.drawable.history) { stringResource(Res.string.history_empty) }
    heading("lately", { stringResource(Res.string.played_lately) }, top = 0.dp)
    found("lately", played.take(LATELY))
}

/** As one types. The line of the sources stays in place once the best ones are above it. */
private fun LazyListScope.typed(search: Search, sources: Boolean) {
    val yours = search.yours ?: return loading()
    val lists = search.lists
    val first = lists.take(LISTS)
    val left = LINES - first.size
    own("lists", first)
    found("yours", yours.take(left), inPlace = true)
    if (sources) item("sources") { AskSources(search) }
    else if (yours.isEmpty() && lists.isEmpty() && search.upToDate) none(search)
    own("more lists", lists.drop(LISTS))
    found("more yours", yours.drop(left), inPlace = true)
}

/** The playlists of the user, in place as the rest. */
private fun LazyListScope.own(key: String, lists: List<UserList>) =
    items(lists.size, { "$key $it" }, { "row" }) { ListRow(lists[it], named = true) }

private fun LazyListScope.answers(search: Search) {
    item("kinds") { Kinds(search) }
    val yours = search.yours ?: return loading()
    val lists = search.lists.take(LISTS)
    val first = yours.take(LINES - lists.size)
    val ids = first.mapTo(HashSet()) { it.id }
    val theirs = search.theirs.filter { it.id !in ids }
    if (first.isNotEmpty() || lists.isNotEmpty()) {
        heading("yours", { stringResource(Res.string.yours) }, top = 12.dp) {
            val actions = LocalActions.current
            val all = yours.size + search.lists.size
            if (all > first.size + lists.size) SeeAll { actions.search(search) }
        }
        own("lists", lists)
        found("yours", first)
    }
    if (theirs.isNotEmpty()) {
        heading(
            "theirs",
            { stringResource(Res.string.from_sources) },
            top = if (first.isEmpty() && lists.isEmpty()) 12.dp else Apart,
        )
        found("theirs", theirs)
    }
    val answered = search.upToDate && !search.loading && search.next == null
    val well = search.problems.isEmpty() && search.stopped == null
    if (yours.isEmpty() && lists.isEmpty() && theirs.isEmpty() && answered && well) none(search)
    endOf(search)
}

private fun LazyListScope.none(search: Search) =
    nothing(Design.drawable.search) { stringResource(Res.string.search_nothing, search.words) }

/**
 * Of all kinds. A track plays alone: what was found with it is not a list. [inPlace] when each
 * letter changes them all: the rows stay and only what they show is new, which costs much less.
 */
private fun LazyListScope.found(key: String, items: List<Item>, inPlace: Boolean = false) =
    items(items.size, { "$key ${if (inPlace) it else items[it].id.value}" }, { "row" }) { i ->
        val actions = LocalActions.current
        val it = items[i]
        ItemRow(
            it,
            {
                if (it.kind == Kind.TRACK) actions.play(listOf(it), 0) else actions.places.open(it)
            },
            named = true,
        )
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AskSources(search: Search) {
    val focus = LocalFocusManager.current
    SegmentedListItem(
        {
            search.submit()
            focus.clearFocus()
        },
        ListItemDefaults.shapes(RectangleShape),
        Modifier.rowMargin(),
        leadingContent = {
            Box(Modifier.size(48.dp), Alignment.Center) {
                Icon(painterResource(Design.drawable.search), null)
            }
        },
        supportingContent = { Text(stringResource(Res.string.ask_sources)) },
        colors = ListItemDefaults.segmentedColors(containerColor = Color.Transparent),
        contentPadding = PaddingValues(8.dp),
    ) {
        Text(
            search.words,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.bodyLargeEmphasized,
        )
    }
}

private val kinds: List<Pair<Kind?, StringResource>> =
    listOf(
        null to Res.string.all,
        Kind.TRACK to Res.string.tracks,
        Kind.ALBUM to Res.string.albums,
        Kind.PERSON to Res.string.artists,
        Kind.PLAYLIST to Res.string.playlists,
    )

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Kinds(search: Search) =
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = pageMargin()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(kinds) { (kind, name) ->
            FilterChip(
                search.kind == kind,
                { search.choose(kind) },
                { Text(stringResource(name)) },
                Controls.chip,
            )
        }
    }

private const val LATELY = 8

/** How many of the user's own playlists come before what else the library has. */
private const val LISTS = 2
