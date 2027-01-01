package org.vehicoule.app.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Category
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.app.demo.DemoCover
import org.vehicoule.app.lists.CoverRow
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.SeeAll
import org.vehicoule.app.lists.cards
import org.vehicoule.app.lists.heading
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.name
import org.vehicoule.app.lists.tracks
import org.vehicoule.app.lists.words
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.ask_again
import org.vehicoule.app.res.silent_sources
import org.vehicoule.app.shell.margin
import org.vehicoule.design.Controls

/** How many tracks of a row that goes on elsewhere. */
internal const val LINES = 4

/** The rows of the plugins, then the page after them as soon as their end is near. */
internal fun LazyListScope.rowsOf(browsed: Browsed) {
    browsed.page.rows.forEachIndexed { i, row ->
        if (row.items.isEmpty()) return@forEachIndexed
        val more = row.more
        heading("row $i", { row.name() }) {
            val places = LocalActions.current.places
            if (more != null) SeeAll { places.open(pageOf(more)) }
        }
        if (row.items.all { it.kind == Kind.TRACK })
            tracks(
                if (more == null) row.items else row.items.take(LINES),
                // The same track may be in two rows, and twice in one.
                key = { "$i $it" },
                all = row.items,
            )
        else item("covers $i", "covers") { CoverRow(row.items) }
    }
    endOf(browsed)
}

/** Under what is there: more of it comes, or why it does not. */
internal fun LazyListScope.endOf(browsed: Browsed) {
    val page = browsed.page
    val stopped = browsed.stopped
    when {
        page.loading -> loading()
        stopped != null || page.problems.isNotEmpty() ->
            item("less") { Silent(browsed, page.problems.map { it.plugin }.distinct()) }
    }
    if (page.next != null && !page.loading && stopped == null)
        item("more") { LaunchedEffect(page.next) { browsed.more() } }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Silent(browsed: Browsed, plugins: List<String>) {
    val actions = LocalActions.current
    val problem =
        browsed.stopped
            ?: Problem.OFFLINE.takeIf { off -> browsed.page.problems.all { it.problem == off } }
    Row(
        Modifier.margin().fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (problem != null) words(problem)
            else
                pluralStringResource(
                    Res.plurals.silent_sources,
                    plugins.size,
                    plugins.joinToString { actions.nameOf(it) },
                ),
            Modifier.weight(1f),
            MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton({ browsed.again() }, Controls.button()) {
            Text(stringResource(Res.string.ask_again), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

internal fun LazyListScope.categories(all: List<Category>, columns: Int) =
    cards(all, columns, { "${it.place.source}" }, gap = 8.dp) { it, modifier ->
        Tile(it, modifier)
    }

/** The whole image, or ink when there is none. */
@Composable
private fun Tile(category: Category, modifier: Modifier) {
    val places = LocalActions.current.places
    val colors = MaterialTheme.colorScheme
    val cover = category.cover
    Surface(
        { places.open(pageOf(category.place)) },
        modifier,
        shape = MaterialTheme.shapes.large,
        color = if (cover == null) colors.primary else colors.surfaceContainerHighest,
        contentColor = if (cover == null) colors.onPrimary else Color.White,
    ) {
        Box(Modifier.heightIn(min = 88.dp), Alignment.BottomStart) {
            if (cover != null)
                DemoCover(
                    cover,
                    MaterialTheme.shapes.large,
                    Modifier.matchParentSize().drawWithContent {
                        drawContent()
                        drawRect(Shade)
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

private val Shade =
    Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.15f),
        1f to Color.Black.copy(alpha = 0.7f),
    )
