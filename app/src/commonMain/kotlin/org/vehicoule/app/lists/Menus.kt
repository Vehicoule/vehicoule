package org.vehicoule.app.lists

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Ability
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.api.parentItem
import org.vehicoule.api.personOf
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.cancel
import org.vehicoule.app.res.create
import org.vehicoule.app.res.delete
import org.vehicoule.app.res.delete_list
import org.vehicoule.app.res.delete_list_why
import org.vehicoule.app.res.device_remove
import org.vehicoule.app.res.download
import org.vehicoule.app.res.new_playlist
import org.vehicoule.app.res.pin_page
import org.vehicoule.app.res.play_last
import org.vehicoule.app.res.play_next
import org.vehicoule.app.res.radio
import org.vehicoule.app.res.remove_saved
import org.vehicoule.app.res.rename
import org.vehicoule.app.res.share
import org.vehicoule.app.res.take_out
import org.vehicoule.app.res.to_album
import org.vehicoule.app.res.to_artist
import org.vehicoule.app.res.unpin
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.page
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.album
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.download
import org.vehicoule.design.res.edit
import org.vehicoule.design.res.person
import org.vehicoule.design.res.pin
import org.vehicoule.design.res.pinned
import org.vehicoule.design.res.play_next
import org.vehicoule.design.res.playlist
import org.vehicoule.design.res.playlist_add
import org.vehicoule.design.res.queue_add
import org.vehicoule.design.res.radio
import org.vehicoule.design.res.share

/** What is open over an item: its menu, then what the menu leads to. */
internal enum class Open {
    MENU,
    LISTS,
    NEW,
    RENAME,
    DELETE,
}

/**
 * All that can be done with [item]. [onTakeOut] when it can leave where it is shown, as [takeOut]
 * says.
 */
@Composable
internal fun ItemMenu(
    item: Item,
    open: Open?,
    onOpen: (Open?) -> Unit,
    onTakeOut: (() -> Unit)? = null,
    takeOut: StringResource = Res.string.take_out,
) {
    val actions = LocalActions.current
    val able by actions.abilities.collectAsState()
    when (open) {
        null -> {}
        Open.MENU ->
            Choices(
                listOf(
                        listOfNotNull(
                            Choice(
                                stringResource(Res.string.play_next),
                                Design.drawable.play_next,
                            ) {
                                actions.next(listOf(item))
                            },
                            Choice(
                                stringResource(Res.string.play_last),
                                Design.drawable.queue_add,
                            ) {
                                actions.last(listOf(item))
                            },
                            Choice(
                                    stringResource(Res.string.add_to_playlist),
                                    Design.drawable.playlist_add,
                                    leads = true,
                                ) {
                                    onOpen(Open.LISTS)
                                }
                                .takeIf { item.kind != Kind.PERSON },
                            deviceChoice(item.id) { actions.download(item) }
                                ?.takeIf { item.kind != Kind.PERSON },
                            Choice(stringResource(Res.string.radio), Design.drawable.radio) {
                                    actions.radio(item)
                                }
                                .takeIf { Ability.RADIO in able[item.universe].orEmpty() },
                            Choice(stringResource(Res.string.share), Design.drawable.share) {
                                actions.share(item)
                            },
                            pinChoice(pageOf(item)) { actions.pin(item, it) }
                                .takeIf { item.kind != Kind.TRACK },
                        ),
                        places(item),
                        listOfNotNull(
                            onTakeOut?.let {
                                Choice(
                                    stringResource(takeOut),
                                    Design.drawable.delete,
                                    onClick = it,
                                )
                            },
                            Choice(
                                    stringResource(Res.string.remove_saved),
                                    Design.drawable.delete,
                                ) {
                                    actions.remove(item)
                                }
                                .takeIf { item.id in actions.marks.saved },
                        ),
                    )
                    .filter { it.isNotEmpty() },
                { onOpen(null) },
                item.title,
            )
        else ->
            ToList(
                item.universe,
                {
                    if (item.kind == Kind.TRACK) it(listOf(item)) else actions.with(item, it)
                },
                open,
                onOpen,
            )
    }
}

/** Where an item leads: its album, and those who made it. */
@Composable
private fun places(item: Item): List<Choice> {
    val places = LocalActions.current.places
    val album = item.parentItem
    val artist = stringResource(Res.string.to_artist)
    val people = item.creators.mapNotNull(item::personOf)
    return listOfNotNull(
        album?.let {
            Choice(stringResource(Res.string.to_album), Design.drawable.album) {
                places.open(it)
            }
        },
    ) +
        people.map { person ->
            Choice(
                if (people.size == 1) artist else person.title,
                Design.drawable.person,
            ) {
                places.open(person)
            }
        }
}

/** The playlists of the user, then a new one. [items] gives what is added, once it is asked for. */
@Composable
internal fun ToList(
    /** Of what is added: music goes on while one looks at videos. */
    universe: Universe,
    items: ((List<Item>) -> Unit) -> Unit,
    open: Open?,
    onOpen: (Open?) -> Unit,
) {
    val actions = LocalActions.current
    val close = { onOpen(null) }
    when (open) {
        Open.LISTS -> {
            val lists by remember(universe) { actions.library.lists(universe) }.collectAsState(null)
            val new =
                Choice(
                    stringResource(Res.string.new_playlist),
                    Design.drawable.add,
                    leads = true,
                ) {
                    onOpen(Open.NEW)
                }
            Choices(
                listOf(
                        listOf(new),
                        lists.orEmpty().map { list ->
                            Choice(list.title, Design.drawable.playlist) {
                                items { actions.add(list, it) }
                            }
                        },
                    )
                    .filter { it.isNotEmpty() },
                close,
                stringResource(Res.string.add_to_playlist),
            )
        }
        Open.NEW ->
            NameChoice(
                stringResource(Res.string.new_playlist),
                stringResource(Res.string.create),
                "",
                close,
            ) { name ->
                items { actions.create(universe, name, it) }
            }
        else -> {}
    }
}

/** What can be done with tracks that are put together for a day. */
@Composable
internal fun TracksMenu(tracks: List<Item>, open: Open?, onOpen: (Open?) -> Unit) {
    val actions = LocalActions.current
    if (open != Open.MENU) return ToList(actions.places.universe, { it(tracks) }, open, onOpen)
    Choices(
        listOf(
            listOf(
                Choice(stringResource(Res.string.play_next), Design.drawable.play_next) {
                    actions.next(tracks)
                },
                Choice(stringResource(Res.string.play_last), Design.drawable.queue_add) {
                    actions.last(tracks)
                },
                Choice(
                    stringResource(Res.string.add_to_playlist),
                    Design.drawable.playlist_add,
                    leads = true,
                ) {
                    onOpen(Open.LISTS)
                },
            ),
        ),
        { onOpen(null) },
    )
}

/** The same for a playlist of the user, which can also be renamed and deleted. */
@Composable
internal fun ListMenu(list: UserList, open: Open?, onOpen: (Open?) -> Unit) {
    val actions = LocalActions.current
    val close = { onOpen(null) }
    when (open) {
        null -> {}
        Open.MENU ->
            Choices(
                listOf(
                    listOfNotNull(
                        Choice(stringResource(Res.string.play_next), Design.drawable.play_next) {
                            actions.with(list, actions::next)
                        },
                        Choice(stringResource(Res.string.play_last), Design.drawable.queue_add) {
                            actions.with(list, actions::last)
                        },
                        deviceChoice(list.id) { actions.download(list) },
                        Choice(stringResource(Res.string.share), Design.drawable.share) {
                                actions.share(list)
                            }
                            .takeIf { list.count > 0 },
                        pinChoice(pageOf(list.id)) { actions.pin(list.id, it) },
                    ),
                    listOf(
                        Choice(
                            stringResource(Res.string.rename),
                            Design.drawable.edit,
                            leads = true,
                        ) {
                            onOpen(Open.RENAME)
                        },
                        Choice(
                            stringResource(Res.string.delete),
                            Design.drawable.delete,
                            leads = true,
                        ) {
                            onOpen(Open.DELETE)
                        },
                    ),
                ),
                close,
                list.title,
            )
        Open.RENAME ->
            NameChoice(list.title, stringResource(Res.string.rename), list.title, close) {
                actions.rename(list, it)
            }
        Open.DELETE -> Delete(list, close)
        else -> {}
    }
}

@Composable
private fun Delete(list: UserList, onClose: () -> Unit) {
    val actions = LocalActions.current
    Ask(
        stringResource(Res.string.delete_list, list.title),
        stringResource(Res.string.delete_list_why),
        stringResource(Res.string.delete),
        onClose,
    ) {
        actions.delete(list)
    }
}

/** It cannot be undone: the only kind of thing that asks first. [verb] is what the button does. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Ask(
    title: String,
    why: String,
    verb: String,
    onClose: () -> Unit,
    onDone: () -> Unit,
) =
    AlertDialog(
        onClose,
        {
            Button(
                {
                    onClose()
                    onDone()
                },
                Controls.button(),
            ) {
                Text(verb)
            }
        },
        dismissButton = {
            TextButton(onClose, Controls.button()) { Text(stringResource(Res.string.cancel)) }
        },
        title = { Text(title) },
        text = { Text(why) },
    )

/** To the device, or off it when it was downloaded. None for what is in a folder of the user. */
@Composable
internal fun deviceChoice(id: ItemId, onDownload: () -> Unit): Choice? {
    val actions = LocalActions.current
    if (actions.inFolder(id)) return null
    return if (id in actions.onDevice)
        Choice(stringResource(Res.string.device_remove), Design.drawable.delete) {
            actions.removeDownloads(setOf(id))
        }
    else
        Choice(
            stringResource(Res.string.download),
            Design.drawable.download,
            onClick = onDownload,
        )
}

/** To the sidebar, or off it. None on a phone, which has no sidebar. */
@Composable
private fun pinChoice(page: String, onPin: (Boolean) -> Unit): Choice? {
    if (!LocalFrame.current.wide) return null
    val actions = LocalActions.current
    val universe = actions.places.universe
    val pins by remember(actions, universe) { actions.library.pins(universe) }.collectAsState(null)
    // Before it is known, nothing says the wrong one.
    val pinned = pins?.any { it.page == page } ?: return null
    return Choice(
        stringResource(if (pinned) Res.string.unpin else Res.string.pin_page),
        if (pinned) Design.drawable.pinned else Design.drawable.pin,
    ) {
        onPin(!pinned)
    }
}

internal fun pageOf(item: Item) = "$ITEM${item.id.value}"

internal fun pageOf(list: ItemId) = "$LIST${list.value}"

/** Those that open on a large image. */
internal fun hasImage(page: String) =
    page.startsWith(ITEM) || page.startsWith(LIST) || page.startsWith(SUGGESTED)

internal const val ITEM = "item "
internal const val LIST = "list "
internal const val SUGGESTED = "suggested "
