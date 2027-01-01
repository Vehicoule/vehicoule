package org.vehicoule.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Player
import org.vehicoule.api.Queue
import org.vehicoule.app.lists.Handle
import org.vehicoule.app.lists.ItemRow
import org.vehicoule.app.lists.Moving
import org.vehicoule.app.lists.length
import org.vehicoule.app.lists.moved
import org.vehicoule.app.lists.rememberMoving
import org.vehicoule.app.lists.trackCount
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.queue_empty
import org.vehicoule.app.res.queue_take_out
import org.vehicoule.app.res.up_next

/**
 * What comes after the track that plays. [above] lines of the [list] come first, and [hidden]
 * pixels of its top are under the cover.
 */
@Composable
internal fun rememberUpNext(
    player: Player,
    list: LazyListState,
    above: Int,
    hidden: () -> Float,
): Moving<Entry> {
    val queue by player.queue.collectAsState()
    var moves by remember { mutableIntStateOf(0) }
    // The queue a move was asked on: until another one comes, the screen is ahead of it.
    var asked by remember { mutableStateOf<Queue?>(null) }
    val rows =
        rememberMoving<Entry>(list, above, { "next ${it.id.value}" }, hidden) { entry, before ->
            val now = player.queue.value
            val goes = now.place(entry, before)
            asked = now.takeIf { goes != null }
            moves++
            if (goes != null) player.move(entry.id, goes.before)
        }
    LaunchedEffect(queue, moves) {
        // Nothing is taken from under the finger.
        snapshotFlow { rows.held }.first { it == null }
        // No answer: the move was refused, and the rows go back.
        if (queue === asked) {
            delay(500)
            // Another row may have been taken meanwhile.
            snapshotFlow { rows.held }.first { it == null }
        }
        val next = queue.entries.drop(queue.current + 1)
        // The list follows its first row by its key, but not to where a shuffle puts it.
        val first = list.firstVisibleItemIndex
        val row = rows.items.getOrNull(first - above)?.id
        val after = rows.items.getOrNull(first - above + 1)?.id
        val now = next.indexOfFirst { it.id == row }
        if (now >= 0 && next.getOrNull(now + 1)?.id != after)
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        Snapshot.withMutableSnapshot {
            rows.items.clear()
            rows.items += next
        }
    }
    return rows
}

/** Where a row goes, null for the end. */
internal class Goes(val before: EntryId?)

/**
 * Where [entry] goes when it is let go over [before]. The queue went on under the finger: what
 * plays, and what has played, no longer moves, and nothing goes back there.
 */
internal fun Queue.place(entry: Entry, before: Entry?): Goes? {
    val next = entries.drop(current + 1)
    if (next.none { it.id == entry.id }) return null
    if (before == null || next.any { it.id == before.id }) return Goes(before?.id)
    // Taken out meanwhile. Otherwise it has played, or plays: the row comes first after it.
    if (entries.none { it.id == before.id }) return null
    return next.first().takeIf { it.id != entry.id }?.let { Goes(it.id) }
}

/** Null when one of them does not say how long it is: the sum would be wrong. */
internal fun lasting(entries: List<Entry>): Long? =
    entries.sumOf { it.item.durationMs ?: return null }.takeIf { it > 0 }

/** Two lines at least: its title, then the rows or why there are none. */
internal fun LazyListScope.upNext(rows: Moving<Entry>, player: Player) {
    item("up next") { Title(player) }
    if (rows.items.isEmpty())
        item("nothing") {
            Text(
                stringResource(Res.string.queue_empty),
                Modifier.padding(horizontal = Edge, vertical = 8.dp),
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    items(rows.items.size, { rows.key(rows.items[it]) }, { "next" }) { i ->
        val entry = rows.items[i]
        val ground = MaterialTheme.colorScheme.surfaceContainer
        ItemRow(
            entry.item,
            { player.jump(entry.id) },
            onTakeOut = { player.remove(entry.id) },
            takeOut = Res.string.queue_take_out,
            // The same track may come again: only the one that plays is in ink.
            current = false,
            modifier =
                moved(rows, entry)
                    .padding(horizontal = Edge - 8.dp)
                    .then(
                        if (rows.held == rows.key(entry))
                            Modifier.background(ground, MaterialTheme.shapes.large)
                        else Modifier,
                    ),
            handle = { Handle(rows, entry, i) {} },
        )
    }
}

@Composable
private fun Title(player: Player) {
    // Not from the rows: they change place under the finger, and there may be thousands of them.
    val queue by player.queue.collectAsState()
    val (count, lasts) =
        remember(queue) {
            val next = queue.entries.drop(queue.current + 1)
            next.size to lasting(next)
        }
    Row(
        Modifier.fillMaxWidth().padding(start = Edge, top = 16.dp, end = Edge, bottom = 8.dp),
        Arrangement.SpaceBetween,
    ) {
        Text(
            stringResource(Res.string.up_next),
            Modifier.alignByBaseline().semantics { heading() },
            style = MaterialTheme.typography.titleLargeEmphasized,
        )
        if (count > 0)
            Text(
                listOfNotNull(trackCount(count), lasts?.let { length(it) }).joinToString(", "),
                Modifier.alignByBaseline(),
                MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
    }
}
