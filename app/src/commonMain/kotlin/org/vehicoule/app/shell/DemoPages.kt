package org.vehicoule.app.shell

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Pin
import org.vehicoule.api.Universe
import org.vehicoule.app.demo.DemoCover
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.books_later
import org.vehicoule.app.res.search
import org.vehicoule.app.res.search_later
import org.vehicoule.app.res.settings
import org.vehicoule.app.res.test_page
import org.vehicoule.app.res.video_later
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.search

// Made-up pages, to try how one moves between them. The real ones take their place from block 3 on.

private const val ITEM = "item "

internal val Pin.page
    get() =
        when (this) {
            is Pin.OfItem -> ITEM + item.id.value
            is Pin.OfList -> "list ${list.id.value}"
        }

internal val Pin.title
    get() =
        when (this) {
            is Pin.OfItem -> item.title
            is Pin.OfList -> list.title
        }

internal val Pin.cover
    get() =
        when (this) {
            is Pin.OfItem -> item.cover
            is Pin.OfList -> list.covers.firstOrNull()
        }

internal suspend fun Library.unpin(pin: Pin) =
    when (pin) {
        is Pin.OfItem -> pin(pin.item, false)
        is Pin.OfList -> pinList(pin.list.id, false)
    }

private fun itemOf(page: String?) =
    DemoItems.all.find { page?.startsWith(ITEM) == true && ITEM + it.id.value == page }

/** What the sidebar offers to pin while its page is open. */
internal fun pinnable(page: String?) = itemOf(page)?.takeIf { it.kind == Kind.ALBUM }

@Composable
internal fun DemoTab(places: Places, universe: Universe, tab: Tab) {
    val items =
        when (tab) {
            Tab.HOME -> DemoItems.albums + DemoItems.tracks
            Tab.EXPLORE -> DemoItems.tracks.sortedBy { it.number }
            Tab.LIBRARY -> DemoItems.tracks.reversed()
        }
    PageList(places, stringResource(tab.title)) {
        when (universe) {
            Universe.MUSIC -> rows(items, places)
            Universe.VIDEO -> nothing(universe.icon) { stringResource(Res.string.video_later) }
            Universe.BOOKS -> nothing(universe.icon) { stringResource(Res.string.books_later) }
        }
    }
}

@Composable
internal fun DemoPage(places: Places, page: String, onTests: () -> Unit) {
    when (page) {
        SETTINGS ->
            OpenedPage(places, stringResource(Res.string.settings)) {
                item {
                    Row(0, 1, onTests, block = true) { Text(stringResource(Res.string.test_page)) }
                }
            }
        SEARCH ->
            OpenedPage(places, stringResource(Res.string.search)) {
                nothing(Design.drawable.search) { stringResource(Res.string.search_later) }
            }
        else -> {
            val item = itemOf(page) ?: return
            val inside = DemoItems.tracks.filter { it.parent?.id == item.id }
            OpenedPage(places, item.title) {
                rows(inside.ifEmpty { DemoItems.albums }, places)
            }
        }
    }
}

private fun LazyListScope.rows(items: List<Item>, places: Places) =
    items(items.size, { items[it].id.value }) { i ->
        val item = items[i]
        Row(
            i,
            items.size,
            { places.open(ITEM + item.id.value) },
            { DemoCover(item.cover, MaterialTheme.shapes.medium, Modifier.size(48.dp)) },
            item.creators
                .takeIf { it.isNotEmpty() }
                ?.let { by -> { Text(by.joinToString { it.name }, maxLines = 1) } },
        ) {
            Text(item.title, overflow = TextOverflow.Ellipsis, maxLines = 1)
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Row(
    index: Int,
    count: Int,
    onClick: () -> Unit,
    leading: @Composable (() -> Unit)? = null,
    supporting: @Composable (() -> Unit)? = null,
    block: Boolean = false,
    content: @Composable () -> Unit,
) =
    SegmentedListItem(
        onClick,
        ListItemDefaults.segmentedShapes(index, count),
        leadingContent = leading,
        supportingContent = supporting,
        colors = if (block) blockColors() else ListItemDefaults.segmentedColors(),
        content = content,
    )
