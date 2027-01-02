package org.vehicoule.app.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Item
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.Open
import org.vehicoule.app.lists.ToList
import org.vehicoule.app.lists.by
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_to_playlist
import org.vehicoule.app.res.like
import org.vehicoule.app.shell.LocalOverImage
import org.vehicoule.app.shell.Tool
import org.vehicoule.design.Joined
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.heart
import org.vehicoule.design.res.heart_on
import org.vehicoule.design.res.open
import org.vehicoule.design.res.playlist_add

/** What is done with the track, on its cover. [icon] is what makes the player small. */
@Composable
internal fun OnCover(
    item: Item,
    icon: DrawableResource,
    name: StringResource,
    onClick: () -> Unit,
) =
    CompositionLocalProvider(LocalOverImage provides true) {
        val actions = LocalActions.current
        val liked = item.id in actions.marks.liked
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = 12.dp),
            Arrangement.SpaceBetween,
        ) {
            Tool(0, icon, name, count = 1, onClick = onClick)
            Row(horizontalArrangement = Arrangement.spacedBy(Joined.space)) {
                Tool(
                    0,
                    if (liked) Design.drawable.heart_on else Design.drawable.heart,
                    Res.string.like,
                    on = liked,
                ) {
                    actions.like(item, !liked)
                }
                Box {
                    var open by remember { mutableStateOf<Open?>(null) }
                    Tool(1, Design.drawable.playlist_add, Res.string.add_to_playlist) {
                        open = Open.LISTS
                    }
                    ToList(item.universe, { it(listOf(item)) }, open) { open = it }
                }
            }
        }
    }

/** The title and who made it, in white on the dark part of the cover. */
@Composable
internal fun Words(item: Item, title: TextStyle, lines: Int = 2) =
    Column(
        Modifier.padding(start = Edge, end = Edge, bottom = 24.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Text(
            item.title,
            Modifier.semantics { heading() },
            Color.White,
            overflow = TextOverflow.Ellipsis,
            maxLines = lines,
            style = title,
        )
        Text(
            item.by.orEmpty(),
            Modifier.padding(end = Play + Edge),
            Color.White,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            style = MaterialTheme.typography.titleMedium,
        )
    }
