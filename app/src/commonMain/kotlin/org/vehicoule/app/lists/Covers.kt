package org.vehicoule.app.lists

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.UserList
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.more
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.onRightClick
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.person
import org.vehicoule.design.trim

/**
 * One cover, or the first four of a playlist. Each picture gets its own corner cut: nothing is cut
 * again when the page moves.
 */
@Composable
internal fun Covers(
    covers: List<Cover>,
    shape: CornerBasedShape?,
    modifier: Modifier,
    none: DrawableResource? = null,
) {
    if (covers.size < 4) return Cover(covers.firstOrNull(), shape ?: RectangleShape, modifier, none)
    val none = CornerSize(0.dp)
    fun quarter(top: Boolean, start: Boolean) =
        shape?.let {
            it.copy(
                if (top && start) it.topStart else none,
                if (top && !start) it.topEnd else none,
                if (!top && !start) it.bottomEnd else none,
                if (!top && start) it.bottomStart else none,
            )
        } ?: RectangleShape
    val corners =
        remember(shape) {
            listOf(true, false).flatMap { top -> listOf(true, false).map { quarter(top, it) } }
        }
    Column(modifier) {
        for (row in 0..1) Row(Modifier.weight(1f)) {
            for (i in row * 2..row * 2 + 1) Cover(
                covers[i],
                corners[i],
                Modifier.weight(1f).fillMaxSize(),
            )
        }
    }
}

/** A person is round, everywhere. */
@Composable
internal fun shapeOf(kind: Kind?) =
    if (kind == Kind.PERSON) CircleShape else MaterialTheme.shapes.large

/** What takes the place of a picture there is none of. */
internal fun iconOf(kind: Kind?) = Design.drawable.person.takeIf { kind == Kind.PERSON }

/** One cover with its words under it, that opens a page. */
@Composable
internal fun CoverCard(
    covers: List<Cover>,
    title: String,
    second: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Kind? = null,
    /** Greyed, a touch opens its menu. */
    there: Boolean = true,
    menu: @Composable (Open?, (Open?) -> Unit) -> Unit = { _, _ -> },
) {
    var open by remember { mutableStateOf<Open?>(null) }
    val round = kind == Kind.PERSON
    Box(
        // Not a Surface: it has no long press, and it would cut each card on a layer of its own.
        modifier
            .trim(MaterialTheme.shapes.large, MaterialTheme.colorScheme.surface)
            .onRightClick { open = Open.MENU }
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = stringResource(Res.string.more),
                onLongClick = { open = Open.MENU },
                onClick = if (there) onClick else ({ open = Open.MENU }),
            )
            .then(if (there) Modifier else Modifier.graphicsLayer { alpha = 0.38f }),
    ) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Covers(
                covers,
                shapeOf(kind),
                Modifier.fillMaxWidth().aspectRatio(1f),
                iconOf(kind),
            )
            val align = if (round) TextAlign.Center else TextAlign.Start
            Text(
                title,
                Modifier.padding(top = 8.dp),
                overflow = TextOverflow.Ellipsis,
                textAlign = align,
                maxLines = 1,
                style = MaterialTheme.typography.titleSmall,
            )
            // A person has one line. An album without an artist keeps the height of its neighbours.
            if (second != null || !round)
                Text(
                    second.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                    maxLines = 1,
                    style = MaterialTheme.typography.bodySmall,
                )
            Spacer(Modifier.height(6.dp))
        }
        menu(open) { open = it }
    }
}

@Composable
internal fun ItemCard(item: Item, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    // Read for this one alone: a heart does not compose them all again.
    val there by
        remember(actions, item.id) { derivedStateOf { item.id !in actions.marks.unavailable } }
    CoverCard(
        listOfNotNull(item.cover),
        item.title,
        if (item.kind == Kind.PERSON) null else item.by,
        {
            if (item.kind == Kind.TRACK) actions.play(listOf(item), 0)
            else actions.places.open(item)
        },
        modifier,
        item.kind,
        there,
    ) { open, onOpen ->
        ItemMenu(item, open, onOpen)
    }
}

@Composable
internal fun ListCard(list: UserList, modifier: Modifier = Modifier) {
    val places = LocalActions.current.places
    CoverCard(
        list.covers,
        list.title,
        trackCount(list.count),
        { places.open(pageOf(list.id)) },
        modifier,
    ) { open, onOpen ->
        ListMenu(list, open, onOpen)
    }
}

/** Two on a phone, as many as fit elsewhere. */
@Composable
internal fun coverColumns(width: Dp) =
    if (LocalFrame.current.wide) (width / 176.dp).toInt().coerceAtLeast(2) else 2

/**
 * [columns] of cards. Lines of an ordinary list, so that one page mixes them with rows and scrolls
 * as one.
 */
internal fun <T> LazyListScope.cards(
    all: List<T>,
    columns: Int,
    key: (T) -> String,
    gap: Dp = 12.dp,
    card: @Composable (T, Modifier) -> Unit,
) {
    val lines = (all.size + columns - 1) / columns
    items(lines, { "cards ${key(all[it * columns])}" }, { "cards" }) { line ->
        Row(
            Modifier.margin().fillMaxWidth().padding(bottom = gap),
            Arrangement.spacedBy(gap),
        ) {
            for (i in line * columns until (line + 1) * columns) {
                // An item that changes place takes its open menu with it.
                if (i < all.size) key(key(all[i])) { card(all[i], Modifier.weight(1f)) }
                else Spacer(Modifier.weight(1f))
            }
        }
    }
}
