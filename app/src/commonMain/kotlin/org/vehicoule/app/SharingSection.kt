package org.vehicoule.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Engine
import org.vehicoule.api.Item
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList

/** Something sent to the app from outside: a link or a `.vehicoule` file. */
sealed interface Incoming {
    data class Link(val url: String) : Incoming

    class File(val bytes: ByteArray) : Incoming

    data class Failed(val reason: String) : Incoming
}

/** One incoming link or file, paired with a monotonic [id] so it is acknowledged once. */
data class PendingIncoming(val id: Long, val value: Incoming)

/**
 * Holds the latest incoming link or file until the UI finishes reading it. Replacing the pending
 * slot keeps memory bounded if another app sends many intents in a row.
 */
class IncomingInbox {
    private data class Slot(val lastId: Long = 0L, val item: PendingIncoming? = null)

    private val slot = MutableStateFlow(Slot())
    val pending: Flow<PendingIncoming?> = slot.map { it.item }.distinctUntilChanged()

    fun offer(item: Incoming) {
        slot.update {
            val id = it.lastId + 1L
            Slot(id, PendingIncoming(id, item))
        }
    }

    fun acknowledge(id: Long) {
        slot.update { if (it.item?.id == id) it.copy(item = null) else it }
    }
}

internal data class SharingUiState(
    val linkInput: String = "",
    val shareStatus: String = "",
    val receiveStatus: String = "",
    val received: Received? = null,
    val backupStatus: String = "",
    val backupSummary: BackupSummary? = null,
    val hasBackupFile: Boolean = false,
)

internal class SharingState(private val engine: Engine, private val pick: Pickers) {
    private val _ui = MutableStateFlow(SharingUiState())
    val ui: StateFlow<SharingUiState> = _ui

    private var backupBytes: ByteArray? = null

    val lists: Flow<List<UserList>> = engine.library.lists(Universe.MUSIC)

    fun onLinkInputChange(text: String) {
        _ui.update { it.copy(linkInput = text) }
    }

    suspend fun shareTrack(item: Item) {
        sendShared(engine.library.share(item))
    }

    suspend fun shareList(list: UserList) {
        sendShared(engine.library.shareList(list.id))
    }

    suspend fun makeListFrom(items: List<Item>) {
        if (items.isEmpty()) return
        val title = "Shared test"
        engine.library.createList(items.first().universe, title, items)
        _ui.update { it.copy(shareStatus = "Created list: $title (${items.size} items)") }
    }

    suspend fun receivePastedLink() {
        val link = _ui.value.linkInput
        if (link.isBlank()) return
        applyReceived(engine.library.receive(link))
    }

    suspend fun receivePickedFile() {
        val bytes = pick.file() ?: return
        applyReceived(engine.library.receive(bytes))
    }

    /**
     * Shows what was received from outside without saving or playing anything. Acknowledges only
     * after handling finishes so a rotation mid-read does not drop the intent.
     */
    suspend fun handleIncoming(pending: PendingIncoming) {
        when (val item = pending.value) {
            is Incoming.Link -> {
                _ui.update { it.copy(linkInput = item.url) }
                applyReceived(engine.library.receive(item.url))
            }
            is Incoming.File -> applyReceived(engine.library.receive(item.bytes))
            is Incoming.Failed ->
                _ui.update { it.copy(received = null, receiveStatus = item.reason) }
        }
        pick.incoming.acknowledge(pending.id)
    }

    suspend fun saveReceivedAsList() {
        val received = _ui.value.received ?: return
        if (received.items.isEmpty()) return
        val universe = received.items.first().universe
        val title = received.title?.takeIf { it.isNotBlank() } ?: received.items.first().title
        engine.library.createList(universe, title, received.items)
        _ui.update { it.copy(receiveStatus = "Saved as list: $title") }
    }

    fun playReceived(index: Int = 0) {
        val received = _ui.value.received ?: return
        if (index !in received.items.indices) return
        engine.player.play(received.items, index)
    }

    fun clearReceived() {
        _ui.update { it.copy(received = null, receiveStatus = "") }
    }

    suspend fun makeBackup() {
        val bytes = engine.settings.backup()
        // The file is written even when the user leaves the page meanwhile.
        val saved =
            withContext(NonCancellable) {
                pick.saveFile("vehicoule-backup.json.gz", bytes).also {
                    if (it) engine.settings.backupSaved()
                }
            }
        val status =
            if (saved) "Backup saved (${bytes.size} bytes)"
            else "Backup not saved (${bytes.size} bytes)"
        _ui.update { it.copy(backupStatus = status) }
    }

    suspend fun readBackup() {
        // A cancelled or failed picker must not leave the previous file ready to restore.
        backupBytes = null
        _ui.update { it.copy(backupSummary = null, hasBackupFile = false, backupStatus = "") }
        val bytes = pick.backupFile() ?: return
        when (val read = engine.settings.readBackup(bytes)) {
            is Answer.Ok -> {
                backupBytes = bytes
                _ui.update {
                    it.copy(
                        backupSummary = read.value,
                        hasBackupFile = true,
                        backupStatus = "Backup read (${bytes.size} bytes)",
                    )
                }
            }
            is Answer.Failed -> {
                backupBytes = null
                _ui.update {
                    it.copy(
                        backupSummary = null,
                        hasBackupFile = false,
                        backupStatus = "Read backup failed: ${read.problem}",
                    )
                }
            }
        }
    }

    suspend fun restoreBackup() {
        val bytes = backupBytes ?: return
        val status =
            when (val done = engine.settings.restore(bytes)) {
                is Answer.Ok -> "Backup restored"
                is Answer.Failed -> "Restore failed: ${done.problem}"
            }
        _ui.update { it.copy(backupStatus = status) }
    }

    fun currentPlayingItem(): Item? = engine.player.state.value.current?.item

    private suspend fun sendShared(answer: Answer<Shared>) {
        when (answer) {
            is Answer.Failed ->
                _ui.update { it.copy(shareStatus = "Share failed: ${answer.problem}") }
            is Answer.Ok ->
                when (val shared = answer.value) {
                    is Shared.Link -> {
                        val _ = pick.shareLink(shared.url)
                        _ui.update { it.copy(shareStatus = shared.url) }
                    }
                    is Shared.File -> {
                        pick.shareFile(shared.name, shared.bytes)
                        _ui.update {
                            it.copy(
                                shareStatus =
                                    "Shared file: ${shared.name} (${shared.bytes.size} bytes)",
                            )
                        }
                    }
                }
        }
    }

    private fun applyReceived(answer: Answer<Received>) {
        when (answer) {
            is Answer.Ok -> {
                val received = answer.value
                val heading = received.title ?: "Shared item"
                _ui.update {
                    it.copy(
                        received = received,
                        receiveStatus = "$heading (${received.items.size})",
                    )
                }
            }
            is Answer.Failed ->
                _ui.update {
                    it.copy(received = null, receiveStatus = "Receive failed: ${answer.problem}")
                }
        }
    }
}

internal class SharingView(
    val state: SharingState,
    val ui: SharingUiState,
    val lists: List<UserList>,
)

@Composable
internal fun rememberSharingView(engine: Engine, pick: Pickers): SharingView {
    val state = remember(engine, pick) { SharingState(engine, pick) }
    val ui by state.ui.collectAsState()
    val lists by state.lists.collectAsState(emptyList())
    LaunchedEffect(state, pick.incoming) {
        pick.incoming.pending.collect { pending ->
            if (pending != null) state.handleIncoming(pending)
        }
    }
    return SharingView(state, ui, lists)
}

internal fun LazyListScope.sharingAndBackup(
    view: SharingView,
    saved: List<Item>,
    scope: CoroutineScope,
) {
    val state = view.state
    val ui = view.ui

    item { Title("Sharing") }
    item {
        val trackToShare = saved.firstOrNull() ?: state.currentPlayingItem()
        Buttons {
            Button(
                { trackToShare?.let { scope.launch { state.shareTrack(it) } } },
                enabled = trackToShare != null,
            ) {
                Text("Share track")
            }
            TextButton(
                { scope.launch { state.makeListFrom(saved.take(5)) } },
                enabled = saved.isNotEmpty(),
            ) {
                Text("New list from saved")
            }
            TextButton({ scope.launch { state.receivePickedFile() } }) {
                Text("Open .vehicoule file")
            }
            if (ui.shareStatus.isNotEmpty()) Text(ui.shareStatus)
        }
    }
    items(view.lists, key = { "share-list ${it.id.value}" }) { list ->
        Line(list.title, "${list.count} items") {
            TextButton({ scope.launch { state.shareList(list) } }) { Text("Share") }
        }
    }
    item {
        TextField(
            ui.linkInput,
            state::onLinkInputChange,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text("Paste a link") },
            singleLine = true,
        )
    }
    item {
        Buttons {
            Button(
                { scope.launch { state.receivePastedLink() } },
                enabled = ui.linkInput.isNotBlank(),
            ) {
                Text("Open link")
            }
            if (ui.receiveStatus.isNotEmpty()) Text(ui.receiveStatus)
        }
    }
    val received = ui.received
    if (received != null) {
        item { Line(received.title ?: "Shared item", "${received.items.size} items") }
        item {
            Buttons {
                Button(
                    { scope.launch { state.saveReceivedAsList() } },
                    enabled = received.items.isNotEmpty(),
                ) {
                    Text("Save as a list")
                }
                Button(
                    { state.playReceived(0) },
                    enabled = received.items.isNotEmpty(),
                ) {
                    Text("Play")
                }
                TextButton(state::clearReceived) { Text("Clear") }
            }
        }
        items(received.items.size, key = { i -> "received $i ${received.items[i].id.value}" }) { i
            ->
            val item = received.items[i]
            Line(item.title, item.creators.joinToString { it.name }) {
                TextButton({ state.playReceived(i) }) { Text("Play") }
            }
        }
    }

    item { Title("Backup") }
    item {
        Buttons {
            Button({ scope.launch { state.makeBackup() } }) { Text("Make backup") }
            TextButton({ scope.launch { state.readBackup() } }) { Text("Read backup") }
            if (ui.hasBackupFile) {
                Button({ scope.launch { state.restoreBackup() } }) { Text("Restore") }
            }
            if (ui.backupStatus.isNotEmpty()) Text(ui.backupStatus)
        }
    }
    val summary = ui.backupSummary
    if (summary != null) {
        item { Line("Backup summary", "${summary.items} items, ${summary.lists} lists") }
        item {
            val plugins =
                summary.plugins.joinToString { it.name.ifBlank { it.id } }.ifEmpty { "None" }
            Line("Plugins (${summary.plugins.size})", plugins)
        }
        item {
            val catalogues = summary.catalogues.joinToString().ifEmpty { "None" }
            Line("Catalogues (${summary.catalogues.size})", catalogues)
        }
    }
}
