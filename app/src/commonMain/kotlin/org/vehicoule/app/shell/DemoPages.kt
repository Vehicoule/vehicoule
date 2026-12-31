package org.vehicoule.app.shell

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Pin
import org.vehicoule.api.Universe
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.lists.ALL
import org.vehicoule.app.lists.AllTracks
import org.vehicoule.app.lists.Door
import org.vehicoule.app.lists.DoorPage
import org.vehicoule.app.lists.EDIT
import org.vehicoule.app.lists.EditPage
import org.vehicoule.app.lists.ITEM
import org.vehicoule.app.lists.ItemPage
import org.vehicoule.app.lists.ItemRow
import org.vehicoule.app.lists.LIST
import org.vehicoule.app.lists.ListPage
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.pageOf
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

internal val Pin.page
    get() =
        when (this) {
            is Pin.OfItem -> pageOf(item)
            is Pin.OfList -> pageOf(list.id)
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

private fun itemOf(page: String?, by: String = ITEM) =
    page?.takeIf { it.startsWith(by) }?.let { DemoItems.find(ItemId(it.removePrefix(by))) }

/** What the sidebar offers to pin while its page is open. */
internal fun pinnable(page: String?): (suspend Library.() -> Unit)? {
    if (page?.startsWith(LIST) == true) return { pinList(ItemId(page.removePrefix(LIST)), true) }
    val item = itemOf(page)?.takeIf { it.kind != Kind.TRACK } ?: return null
    return { pin(item, true) }
}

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
internal fun OpenPage(places: Places, opened: Opened, onTests: () -> Unit) {
    val page = opened.page
    when (page) {
        SETTINGS ->
            OpenedPage(places, stringResource(Res.string.settings)) {
                item {
                    Row(0, 1, onTests) { Text(stringResource(Res.string.test_page)) }
                }
            }
        SEARCH ->
            OpenedPage(places, stringResource(Res.string.search)) {
                nothing(Design.drawable.search) { stringResource(Res.string.search_later) }
            }
        else -> {
            val door = Door.entries.find { it.page == page }
            when {
                door != null -> DoorPage(door)
                page.startsWith(LIST) -> ListPage("$opened", ItemId(page.removePrefix(LIST)))
                page.startsWith(EDIT) -> EditPage(ItemId(page.removePrefix(EDIT)))
                page.startsWith(ALL) -> itemOf(page, ALL)?.let { AllTracks(places, it) }
                else -> itemOf(page)?.let { ItemPage("$opened", it) }
            }
        }
    }
}

private fun LazyListScope.rows(items: List<Item>, places: Places) =
    items(items.size, { items[it].id.value }) { i ->
        val item = items[i]
        val actions = LocalActions.current
        ItemRow(
            item,
            {
                if (item.kind == Kind.TRACK) actions.play(listOf(item), 0)
                else places.open(pageOf(item))
            },
        )
    }

/** Rows of settings stand on the page as grey blocks. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Row(index: Int, count: Int, onClick: () -> Unit, content: @Composable () -> Unit) =
    SegmentedListItem(
        onClick,
        ListItemDefaults.segmentedShapes(index, count),
        Modifier.margin(),
        colors = blockColors(),
        content = content,
    )
