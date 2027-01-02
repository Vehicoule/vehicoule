package org.vehicoule.app.shell

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Pin
import org.vehicoule.api.Universe
import org.vehicoule.app.browse.CATEGORIES
import org.vehicoule.app.browse.CategoriesPage
import org.vehicoule.app.browse.INSIDE
import org.vehicoule.app.browse.InsidePage
import org.vehicoule.app.browse.SearchPage
import org.vehicoule.app.browse.SuggestedPage
import org.vehicoule.app.browse.insideOf
import org.vehicoule.app.lists.ALL
import org.vehicoule.app.lists.Actions
import org.vehicoule.app.lists.AllTracks
import org.vehicoule.app.lists.Door
import org.vehicoule.app.lists.DoorPage
import org.vehicoule.app.lists.EDIT
import org.vehicoule.app.lists.EditPage
import org.vehicoule.app.lists.ITEM
import org.vehicoule.app.lists.ItemPage
import org.vehicoule.app.lists.LIST
import org.vehicoule.app.lists.ListPage
import org.vehicoule.app.lists.QUESTIONS
import org.vehicoule.app.lists.QuestionsPage
import org.vehicoule.app.lists.SUGGESTED
import org.vehicoule.app.lists.pageOf
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.books_later
import org.vehicoule.app.res.video_later
import org.vehicoule.app.settings.SETTINGS
import org.vehicoule.app.settings.SettingsPages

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

internal val Pin.covers
    get() =
        when (this) {
            is Pin.OfItem -> listOfNotNull(item.cover)
            is Pin.OfList -> list.covers
        }

internal val Pin.round
    get() = this is Pin.OfItem && item.kind == Kind.PERSON

internal fun Actions.unpin(pin: Pin) =
    when (pin) {
        is Pin.OfItem -> pin(pin.item, false)
        is Pin.OfList -> pin(pin.list.id, false)
    }

internal fun Places.open(pin: Pin) = open(pin.page, (pin as? Pin.OfItem)?.item)

/** What the sidebar offers to pin while its page is open. */
internal fun pinnable(opened: Opened?): (Actions.() -> Unit)? {
    val page = opened?.page ?: return null
    if (page.startsWith(LIST)) return { pin(ItemId(page.removePrefix(LIST)), true) }
    val item = opened.item?.takeIf { page.startsWith(ITEM) && it.kind != Kind.TRACK }
    return item?.let { { pin(it, true) } }
}

/** Video and books have their places, and nothing in them yet. */
@Composable
internal fun LaterPage(places: Places, universe: Universe, tab: Tab) = UnderBar {
    PageList(places, stringResource(tab.title)) {
        nothing(universe.icon) {
            stringResource(
                if (universe == Universe.VIDEO) Res.string.video_later else Res.string.books_later,
            )
        }
    }
}

@Composable
internal fun OpenPage(places: Places, opened: Opened) {
    val page = opened.page
    if (page.startsWith(SETTINGS)) return SettingsPages(page)
    when (page) {
        CATEGORIES -> CategoriesPage()
        QUESTIONS -> QuestionsPage()
        else -> {
            val door = Door.entries.find { it.page == page }
            when {
                door != null -> DoorPage(door)
                page.startsWith(SEARCH) -> SearchPage(page, opened.universe)
                page.startsWith(INSIDE) -> insideOf(page)?.let { InsidePage(it) }
                page.startsWith(SUGGESTED) -> SuggestedPage("$opened", page)
                page.startsWith(LIST) -> ListPage("$opened", ItemId(page.removePrefix(LIST)))
                page.startsWith(EDIT) -> EditPage(ItemId(page.removePrefix(EDIT)))
                page.startsWith(ALL) -> opened.item?.let { AllTracks(places, it) }
                else -> opened.item?.let { ItemPage("$opened", it) }
            }
        }
    }
}
