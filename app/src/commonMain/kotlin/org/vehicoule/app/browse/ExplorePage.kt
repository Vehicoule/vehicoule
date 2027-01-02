package org.vehicoule.app.browse

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Place
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.ItemCard
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.cards
import org.vehicoule.app.lists.coverColumns
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.tracks
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.categories
import org.vehicoule.app.res.explore
import org.vehicoule.app.res.explore_empty
import org.vehicoule.app.res.nothing_here
import org.vehicoule.app.res.welcome_sources
import org.vehicoule.app.settings.MORE_PLUGINS
import org.vehicoule.app.settings.SOURCES
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.PageList
import org.vehicoule.app.shell.UnderBar
import org.vehicoule.app.shell.nothing
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.explore as exploreIcon
import org.vehicoule.design.res.music

/** "What is there?": nothing here depends on what one likes. */
@Composable
internal fun ExplorePage() = UnderBar {
    val actions = LocalActions.current
    val places = actions.places
    val browsed = remember(actions, actions.turn) { actions.browse(Place.Explore(Universe.MUSIC)) }
    BoxWithConstraints {
        val columns = tiles(maxWidth)
        PageList(places, stringResource(Res.string.explore)) {
            val page = browsed.page
            val shown = if (columns > 4) columns else TILES / columns * columns
            if (page.categories.isNotEmpty()) {
                heading("categories", { stringResource(Res.string.categories) }, top = 0.dp) {
                    if (page.categories.size > shown) SeeAll { places.open(CATEGORIES) }
                }
                categories(page.categories.take(shown), columns)
            }
            if (browsed.nothingThere)
                nothing(Design.drawable.exploreIcon, { AddSources() }) {
                    stringResource(Res.string.explore_empty)
                }
            rowsOf(browsed, first = page.categories.isEmpty())
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AddSources() {
    val actions = LocalActions.current
    val open = {
        // One of those that are there may only be turned off.
        val none = actions.plugins.installed.value.isEmpty()
        actions.places.open(if (none) MORE_PLUGINS else SOURCES)
    }
    Button(open, Controls.button()) { Text(stringResource(Res.string.welcome_sources)) }
}

/** All the categories of Explore. */
@Composable
internal fun CategoriesPage() {
    val actions = LocalActions.current
    val browsed = remember(actions, actions.turn) { actions.browse(Place.Explore(Universe.MUSIC)) }
    BoxWithConstraints {
        val columns = tiles(maxWidth)
        OpenedPage(actions.places, stringResource(Res.string.categories)) {
            categories(browsed.page.categories, columns)
            if (browsed.nothingThere)
                nothing(Design.drawable.exploreIcon) { stringResource(Res.string.nothing_here) }
            endOf(browsed)
        }
    }
}

/** A category, or the whole of a row. */
@Composable
internal fun InsidePage(place: Place.Inside) {
    val actions = LocalActions.current
    val browsed = remember(actions, place, actions.turn) { actions.browse(place) }
    BoxWithConstraints {
        val tiles = tiles(maxWidth)
        val covers = coverColumns(maxWidth)
        OpenedPage(actions.places, place.title) {
            val page = browsed.page
            categories(page.categories, tiles)
            val only = page.rows.singleOrNull()
            if (only != null && only.items.isNotEmpty() && page.categories.isEmpty()) {
                whole(only.items, covers)
                endOf(browsed)
            } else {
                if (browsed.nothingThere)
                    nothing(Design.drawable.music) { stringResource(Res.string.nothing_here) }
                rowsOf(browsed, first = page.categories.isEmpty())
            }
        }
    }
}

/** A source may give the same one twice: a track stays where it is, a cover is there once. */
private fun LazyListScope.whole(items: List<Item>, columns: Int) =
    if (items.all { it.kind == Kind.TRACK }) tracks(items, key = { "$it" })
    else
        cards(items.distinctBy { it.id }, columns, { it.id.value }) { it, modifier ->
            ItemCard(it, modifier)
        }

/** Two in a line on a phone, one when large text would be cut in the middle of its words. */
@Composable
private fun tiles(width: Dp): Int {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    return (width / (200.dp * scale)).toInt().coerceAtLeast(if (scale > 1.3f) 1 else 2)
}

private const val TILES = 8

internal const val CATEGORIES = "categories"
internal const val INSIDE = "inside "

/** Its title comes last: anything may be in it. */
internal fun pageOf(place: Place) =
    when (place) {
        is Place.Inside ->
            with(place) { "$INSIDE$universe\n${source.plugin}\n${source.id}\n$title" }
        // A whole tab is not a page over another one.
        is Place.Home,
        is Place.Explore -> CATEGORIES
    }

internal fun insideOf(page: String): Place.Inside? {
    if (!page.startsWith(INSIDE)) return null
    val parts = page.removePrefix(INSIDE).split('\n', limit = 4)
    if (parts.size < 4) return null
    val universe = Universe.entries.find { it.name == parts[0] } ?: return null
    return Place.Inside(universe, parts[3], Source(parts[1], parts[2]))
}
