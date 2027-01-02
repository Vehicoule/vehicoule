package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Received
import org.vehicoule.app.Incoming
import org.vehicoule.app.IncomingInbox
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.a_playlist
import org.vehicoule.app.res.album
import org.vehicoule.app.res.artist
import org.vehicoule.app.res.keep
import org.vehicoule.app.res.keep_list
import org.vehicoule.app.res.not_a_link
import org.vehicoule.app.res.play
import org.vehicoule.app.settings.Act
import org.vehicoule.app.settings.Panel

/** What other people send. It is read and shown: nothing is kept or played by itself. */
@Stable
internal class Inbox(
    private val library: Library,
    private val incoming: IncomingInbox,
    private val say: suspend (StringResource) -> Unit,
) {
    /** What is shown, and the number it came with. */
    private var shown by mutableStateOf<Pair<Long, Received>?>(null)
    val received
        get() = shown?.second

    val number
        get() = shown?.first

    /** One after the other: the next one waits until this one is closed. */
    suspend fun follow() = coroutineScope {
        incoming.pending.collect { pending ->
            if (pending == null || pending.id == number) return@collect
            snapshotFlow { received }.first { it == null }
            val answer =
                when (val sent = pending.value) {
                    is Incoming.Link -> library.receive(sent.url)
                    is Incoming.File -> library.receive(sent.bytes)
                    is Incoming.Failed -> null
                }
            val read = (answer as? Answer.Ok)?.value?.takeIf { it.items.isNotEmpty() }
            if (read != null) shown = pending.id to read
            else {
                incoming.acknowledge(pending.id)
                launch { say(Res.string.not_a_link) }
            }
        }
    }

    /** Only now is it over: a screen that Android makes again shows it again. */
    fun forget() {
        number?.let(incoming::acknowledge)
        shown = null
    }
}

/** One thing, or a playlist. */
internal val Received.isList
    get() = title != null || items.size > 1

@Composable
internal fun Arrivals() {
    val actions = LocalActions.current
    val inbox = actions.inbox
    LaunchedEffect(inbox) { inbox.follow() }
    val received = inbox.received ?: return
    // The next one has a sheet of its own.
    key(inbox.number) { Arrival(received) }
}

@Composable
private fun Arrival(received: Received) {
    val actions = LocalActions.current
    val inbox = actions.inbox
    val item = received.items.first()
    val list = received.isList
    Panel(
        received.title?.ifBlank { null } ?: item.title,
        inbox::forget,
        Act(stringResource(Res.string.play)) { actions.play(received) },
        listOf(
            Act(stringResource(if (list) Res.string.keep_list else Res.string.keep)) {
                actions.keep(received)
            },
        ),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val covers = if (list) received.items.mapNotNull { it.cover }.distinct() else null
            Covers(
                covers ?: listOfNotNull(item.cover),
                shapeOf(item.kind.takeIf { !list }),
                Modifier.size(96.dp),
                iconOf(item.kind.takeIf { !list }),
            )
            Column {
                Text(
                    when {
                        list -> stringResource(Res.string.a_playlist)
                        item.kind == Kind.ALBUM -> stringResource(Res.string.album)
                        item.kind == Kind.PERSON -> stringResource(Res.string.artist)
                        else -> item.by.orEmpty()
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                val more =
                    if (list) trackCount(received.items.size)
                    else if (item.kind == Kind.TRACK) item.parent?.title else item.by
                if (more != null && item.kind != Kind.PERSON)
                    Text(
                        more,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
            }
        }
    }
}
