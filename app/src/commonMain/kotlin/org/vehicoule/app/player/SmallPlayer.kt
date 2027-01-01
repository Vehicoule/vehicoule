package org.vehicoule.app.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.app.lists.Heart
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.by
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.play
import org.vehicoule.app.res.player_open
import org.vehicoule.app.res.stop
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.design.Controls
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlayProgress
import org.vehicoule.design.PlaySize
import org.vehicoule.design.rememberPlayCorner

/**
 * What plays, above the tabs. Once the large player is there, it only keeps its place: the large
 * one draws the cover and the button on their way.
 */
@Composable
internal fun SmallPlayer(
    growth: Growth,
    item: Item,
    playing: Boolean,
    progress: () -> Float,
    onPlay: (Boolean) -> Unit,
) {
    val actions = LocalActions.current
    val stop = stringResource(Res.string.stop)
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .offset { IntOffset(0, growth.away.roundToInt()) }
            .leads(growth)
            .drawWithContent { if (!growth.seen) drawContent() },
        Arrangement.spacedBy(4.dp, Alignment.End),
        Alignment.CenterVertically,
    ) {
        Surface(
            Modifier.weight(1f, fill = false).widthIn(max = 480.dp).onPlaced {
                growth.bar = it.place
            },
            Controls.shape,
            smallGround(),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(
                        onClickLabel = stringResource(Res.string.player_open),
                        role = Role.Button,
                    ) {
                        growth.go(true)
                    }
                    .semantics {
                        // What pushing it down does, for who cannot.
                        customActions =
                            listOf(
                                CustomAccessibilityAction(stop) {
                                    growth.leave()
                                    true
                                },
                            )
                    }
                    .heightIn(min = 64.dp)
                    .padding(start = 8.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
                Arrangement.spacedBy(12.dp),
                Alignment.CenterVertically,
            ) {
                Cover(
                    item.cover,
                    MaterialTheme.shapes.large,
                    Modifier.size(48.dp).onPlaced { growth.cover = it.place },
                )
                SmallWords(item, Modifier.weight(1f).onPlaced { growth.words = it.place }) {
                    Heart(item.id in actions.marks.liked) { actions.like(item, it) }
                }
            }
        }
        val corner = rememberPlayCorner(playing, PlaySize.MEDIUM)
        // Nothing moves under the large one.
        PlayProgress(corner, playing && !growth.seen, progress) {
            Box(Modifier.onPlaced { growth.play = it.place }) {
                PlayButton(playing, onPlay, stringResource(Res.string.play), corner)
            }
        }
    }
}

/** The title, who made it and the [heart]. */
@Composable
internal fun SmallWords(item: Item, modifier: Modifier, heart: @Composable () -> Unit) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                item.by.orEmpty(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        heart()
    }

/** All of it, even what the edge of the screen cuts. */
private val LayoutCoordinates.place
    get() = Rect(positionInRoot(), size.toSize())

/** Grey on the white page of a phone, white on the grey of a wider window. */
@Composable
internal fun smallGround() =
    with(MaterialTheme.colorScheme) { if (LocalFrame.current.wide) surface else surfaceDim }
