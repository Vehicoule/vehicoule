package org.vehicoule.app.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Category
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Row as ItemsRow
import org.vehicoule.app.lists.Apart
import org.vehicoule.app.lists.CoverRow
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.cards
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.name
import org.vehicoule.app.lists.tracks
import org.vehicoule.app.lists.words
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.pictures.TileShade
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.ask_again
import org.vehicoule.app.res.silent_sources
import org.vehicoule.app.shell.margin
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.error
import org.vehicoule.design.trim

/** How many tracks of a row that goes on elsewhere. */
internal const val LINES = 4

/**
 * The rows of the plugins, then the page after them as soon as their end is near. They are the
 * [first] thing of their page, or come after something else.
 */
internal fun LazyListScope.rowsOf(browsed: Browsed, first: Boolean = false) {
    val start = browsed.page.rows.indexOfFirst { it.items.isNotEmpty() }
    browsed.page.rows.forEachIndexed { i, row ->
        if (row.items.isNotEmpty())
            sourceRow("$i", row, top = if (first && i == start) 0.dp else Apart)
    }
    endOf(browsed)
}

/** One row of a source: four of its tracks when it goes on, or covers. */
internal fun LazyListScope.sourceRow(key: String, row: ItemsRow, top: Dp = Apart) {
    val more = row.more
    heading("row $key", { row.name() }, top) {
        val places = LocalActions.current.places
        if (more != null) SeeAll { places.open(pageOf(more)) }
    }
    if (row.items.all { it.kind == Kind.TRACK })
        tracks(
            if (more == null) row.items else row.items.take(LINES),
            // The same track may be in two rows, and twice in one.
            key = { "$key $it" },
            all = row.items,
        )
    else item("covers $key", "covers") { CoverRow(row.items) }
}

/** Under what is there: more of it comes, or why it does not. */
internal fun LazyListScope.endOf(coming: Coming) {
    when {
        coming.loading -> loading()
        coming.stopped != null || coming.problems.isNotEmpty() -> item("less") { Silent(coming) }
    }
    if (coming.next != null && !coming.loading && coming.stopped == null)
        item("more") { LaunchedEffect(coming.next) { coming.more() } }
}

@Composable
private fun Silent(coming: Coming) {
    val actions = LocalActions.current
    val plugins = coming.problems.map { it.plugin }.distinct()
    val problem =
        coming.stopped
            ?: Problem.OFFLINE.takeIf { off -> coming.problems.all { it.problem == off } }
    Less(
        if (problem != null) words(problem)
        else
            pluralStringResource(
                Res.plurals.silent_sources,
                plugins.size,
                plugins.joinToString { actions.nameOf(it) },
            ),
        again = coming::again,
    )
}

/** One line that says [why] there is no more, and asks again. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Less(why: String, modifier: Modifier = Modifier.margin(), again: () -> Unit) =
    Row(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(Design.drawable.error),
            null,
            Modifier.size(24.dp),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            why,
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(again, Controls.button()) {
            Text(stringResource(Res.string.ask_again), color = MaterialTheme.colorScheme.onSurface)
        }
    }

internal fun LazyListScope.categories(all: List<Category>, columns: Int) =
    cards(all.distinctBy { it.place.source }, columns, { "${it.place.source}" }, gap = 8.dp) {
        it,
        modifier ->
        Tile(it, modifier)
    }

/** The whole image, or ink when there is none. */
@Composable
private fun Tile(category: Category, modifier: Modifier) {
    val places = LocalActions.current.places
    val colors = MaterialTheme.colorScheme
    val cover = category.cover
    val ink = if (cover == null) colors.onPrimary else Color.White
    // The ripple takes the colour of what is around it.
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(
            // Not a Surface: it would cut each tile on a layer of its own.
            modifier
                .trim(MaterialTheme.shapes.large, colors.surface)
                .background(if (cover == null) colors.primary else colors.surfaceContainerHighest)
                .clickable(role = Role.Button) { places.open(pageOf(category.place)) }
                .heightIn(min = 88.dp),
            Alignment.BottomStart,
        ) {
            if (cover != null)
                Cover(
                    cover,
                    RectangleShape,
                    Modifier.matchParentSize().drawWithContent {
                        drawContent()
                        drawRect(TileShade)
                    },
                )
            Text(
                category.place.title,
                Modifier.padding(12.dp),
                overflow = TextOverflow.Ellipsis,
                maxLines = 2,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}
