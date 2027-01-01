package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList

/** The one of this page. It stays while the page goes away for another universe. */
@Composable
internal fun rememberUniverse(): Universe {
    val places = LocalActions.current.places
    return remember { places.universe }
}

/** What a page shows of a playlist of the user. [gone] once it is known not to be there. */
internal class Shown(val list: UserList?, val gone: Boolean)

/** One that is being deleted stays there while its page slides away. */
@Composable
internal fun rememberUserList(id: ItemId): Shown {
    val actions = LocalActions.current
    val universe = rememberUniverse()
    val lists by rememberSeen("lists $universe") { actions.library.lists(universe) }
    var known by remember(id) { mutableStateOf<UserList?>(null) }
    val leaves = actions.deleting == id || actions.places.all.none { it.page.isOf(id) }
    val list = lists?.find { it.id == id } ?: known.takeIf { leaves }
    SideEffect { known = list }
    return Shown(list, gone = lists != null && list == null)
}

private fun String.isOf(list: ItemId) = this == pageOf(list) || this == EDIT + list.value
