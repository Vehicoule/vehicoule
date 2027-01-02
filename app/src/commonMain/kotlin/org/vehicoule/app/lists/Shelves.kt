package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.clear
import org.vehicoule.app.res.history
import org.vehicoule.app.res.history_clear
import org.vehicoule.app.res.history_clear_ask
import org.vehicoule.app.res.history_clear_why
import org.vehicoule.app.res.history_empty
import org.vehicoule.app.res.liked_empty
import org.vehicoule.app.res.liked_tracks
import org.vehicoule.app.res.most_played
import org.vehicoule.app.res.offline
import org.vehicoule.app.res.offline_empty
import org.vehicoule.app.res.play
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.settings.OfflinePage
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.nothing
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.download
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.history
import org.vehicoule.design.res.play
import org.vehicoule.design.res.shuffle
import org.vehicoule.design.res.trending

/** The doors of the library. Each opens a list of tracks. */
internal enum class Door(
    val title: StringResource,
    val icon: DrawableResource,
    val empty: StringResource,
) {
    LIKED(Res.string.liked_tracks, Design.drawable.heart, Res.string.liked_empty),
    OFFLINE(Res.string.offline, Design.drawable.download, Res.string.offline_empty),
    HISTORY(Res.string.history, Design.drawable.history, Res.string.history_empty),
    MOST_PLAYED(Res.string.most_played, Design.drawable.trending, Res.string.history_empty);

    val page
        get() = "door $name"
}

@Composable
internal fun DoorPage(door: Door) {
    val actions = LocalActions.current
    if (door == Door.HISTORY) return History()
    if (door == Door.OFFLINE) return OfflinePage()
    val universe = rememberUniverse()
    val tracks by
        rememberSeen("$door $universe") {
            actions.library.shelf(
                when (door) {
                    Door.LIKED -> Shelf.LIKED
                    else -> Shelf.MOST_PLAYED
                },
                universe,
                setOf(Kind.TRACK),
            )
        }
    OpenedPage(actions.places, stringResource(door.title)) {
        val all = tracks ?: return@OpenedPage loading()
        if (all.isEmpty()) return@OpenedPage nothing(door)
        item("play") { PlayAll(all) }
        tracks(all, numbered = door == Door.MOST_PLAYED)
    }
}

private fun LazyListScope.nothing(door: Door) = nothing(door.icon) { stringResource(door.empty) }

/** Both ways to play a whole list, where there is no cover to put a play button on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayAll(tracks: List<Item>) {
    val actions = LocalActions.current
    FlowRow(
        Modifier.margin().padding(bottom = 12.dp),
        Arrangement.spacedBy(Joined.space),
        Arrangement.spacedBy(Joined.space),
    ) {
        Button({ actions.play(tracks, 0) }, Joined.button(0, 2)) {
            ButtonIcon(Design.drawable.play)
            Text(stringResource(Res.string.play))
        }
        FilledTonalButton(
            { actions.play(tracks, null) },
            Joined.button(1, 2),
            colors = Quiet.button,
        ) {
            ButtonIcon(Design.drawable.shuffle)
            Text(stringResource(Res.string.shuffle))
        }
    }
}

@Composable
private fun ButtonIcon(icon: DrawableResource) =
    Icon(
        painterResource(icon),
        null,
        Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize),
    )

/** What was played, by day. */
@Composable
private fun History() {
    val actions = LocalActions.current
    val universe = rememberUniverse()
    val played by rememberSeen("history $universe") { actions.library.history(universe) }
    val days = remember(played) { played?.let(::byDay) }
    val tracks = remember(played) { played.orEmpty().map { it.item } }
    var asking by remember { mutableStateOf(false) }
    if (asking)
        Ask(
            stringResource(Res.string.history_clear_ask),
            stringResource(Res.string.history_clear_why),
            stringResource(Res.string.clear),
            { asking = false },
            actions::clearHistory,
        )
    OpenedPage(actions.places, stringResource(Res.string.history)) {
        val all = days ?: return@OpenedPage loading()
        if (all.isEmpty()) return@OpenedPage nothing(Door.HISTORY)
        var from = 0
        for ((day, inside) in all) {
            val first = from == 0
            heading("$day", { dayName(day) }, top = if (first) 0.dp else Apart) {
                // Once, beside the last day.
                if (first) Clear { asking = true }
            }
            // A track may have been played twice on the same day.
            tracks(
                tracks.subList(from, from + inside.size),
                key = { "$day ${inside[it].atMs} $it" },
                all = tracks,
                from = from,
            )
            from += inside.size
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Clear(onClick: () -> Unit) =
    Named(stringResource(Res.string.history_clear), under = true) {
        IconButton(onClick, Controls.icon) { Icon(painterResource(Design.drawable.delete), it) }
    }
