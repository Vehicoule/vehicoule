package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Folder
import org.vehicoule.api.FolderState
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.app.lists.Choice
import org.vehicoule.app.lists.Choices
import org.vehicoule.app.lists.Handle
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.Moving
import org.vehicoule.app.lists.grouped
import org.vehicoule.app.lists.moved
import org.vehicoule.app.lists.rememberMoving
import org.vehicoule.app.lists.trackCount
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add_folder
import org.vehicoule.app.res.add_plugin
import org.vehicoule.app.res.choose_again
import org.vehicoule.app.res.folder_failed
import org.vehicoule.app.res.folder_lost
import org.vehicoule.app.res.folder_reading
import org.vehicoule.app.res.folder_remove
import org.vehicoule.app.res.folder_scanning
import org.vehicoule.app.res.folders
import org.vehicoule.app.res.plugin_failing
import org.vehicoule.app.res.plugin_update_waits
import org.vehicoule.app.res.plugins
import org.vehicoule.app.res.plugins_update
import org.vehicoule.app.res.scan_again
import org.vehicoule.app.res.sources
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.folder
import org.vehicoule.design.res.plugin
import org.vehicoule.design.res.update

/** Where what is shown and played comes from: the plugins, in their order, then the folders. */
@Composable
internal fun SourcesPage() {
    val actions = LocalActions.current
    val sources = actions.sources
    val installed by actions.plugins.installed.collectAsState()
    val folders by actions.library.folders.collectAsState()
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    val scroll = rememberLazyListState()
    val rows = rememberPlugins(installed, scroll)
    OpenedPage(actions.places, stringResource(Res.string.sources), scroll) {
        group("plugins", { stringResource(Res.string.plugins) }, top = 0.dp) {
            if (installed.isNotEmpty())
                Again(stringResource(Res.string.plugins_update), sources.updating, sources::update)
        }
        plugins(rows, installed) { open = it }
        item("add plugin") {
            SettingRow(
                At(rows.items.size, rows.items.size + 1),
                stringResource(Res.string.add_plugin),
                icon = Design.drawable.add,
                leads = true,
            ) {
                actions.places.open(MORE_PLUGINS)
            }
        }
        group("folders", { stringResource(Res.string.folders) }) {
            if (folders.isNotEmpty())
                Again(stringResource(Res.string.scan_again), sources.scanning, sources::scan)
        }
        items(folders.size, { "folder ${folders[it].location}" }) { i ->
            FolderRow(At(i, folders.size + 1), folders[i])
        }
        item("add folder") {
            SettingRow(
                At(folders.size, folders.size + 1),
                stringResource(Res.string.add_folder),
                icon = Design.drawable.add,
            ) {
                sources.addFolder(actions.pick.folder)
            }
        }
    }
    installed.find { it.info.id == open }?.let { InstalledSheet(it) { open = null } }
}

/** Asks for something again, and says that it is under way. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Again(name: String, running: Boolean, onClick: () -> Unit) =
    Named(name, under = true) {
        IconButton(onClick, Controls.icon, enabled = !running) {
            if (running)
                LoadingIndicator(Modifier.size(32.dp).semantics { contentDescription = it })
            else Icon(painterResource(Design.drawable.update), it)
        }
    }

/** The identifiers in the order of the screen, which is ahead of what is written. */
@Composable
private fun rememberPlugins(
    installed: List<InstalledPlugin>,
    scroll: LazyListState,
): Moving<String> {
    val sources = LocalActions.current.sources
    var writing by remember { mutableIntStateOf(0) }
    var written by remember { mutableIntStateOf(0) }
    lateinit var rows: Moving<String>
    rows =
        rememberMoving(
            scroll,
            // The title of the group, and on a computer that of the page.
            above = if (LocalFrame.current.wide) 2 else 1,
            { "plugin $it" },
        ) { _, _ ->
            writing++
            sources.order(rows.items.toList()) {
                writing--
                written++
            }
        }
    val ids = installed.map { it.info.id }
    // There from the first frame: the page does not grow under the eye.
    remember(rows) { rows.items += ids }
    // Refused at once, nothing but the count of answers has changed.
    LaunchedEffect(ids, writing, written) {
        snapshotFlow { rows.held == null }.first { it }
        if (writing == 0 && rows.items.toList() != ids) {
            rows.items.clear()
            rows.items += ids
        }
    }
    return rows
}

private fun LazyListScope.plugins(
    rows: Moving<String>,
    installed: List<InstalledPlugin>,
    onOpen: (String) -> Unit,
) =
    items(rows.items.size, { rows.key(rows.items[it]) }, { "plugin" }) { i ->
        val id = rows.items[i]
        val plugin = installed.find { it.info.id == id } ?: return@items
        val sources = LocalActions.current.sources
        SettingRow(
            At(i, rows.items.size + 1),
            plugin.info.name,
            when {
                plugin.update != null -> stringResource(Res.string.plugin_update_waits)
                plugin.enabled && plugin.failing -> stringResource(Res.string.plugin_failing)
                else -> plugin.info.description ?: abilitiesOf(plugin.info)
            },
            modifier = moved(rows, id),
            start =
                if (rows.items.size > 1) ({ HandleIcon(rows, id, i) })
                else ({ RowIcon(Design.drawable.plugin) }),
            end = {
                Switch(
                    plugin.enabled,
                    { sources.enable(id, it) },
                    Modifier.semantics { contentDescription = plugin.info.name },
                )
            },
        ) {
            onOpen(id)
        }
    }

/** In line with the icons of the other rows: what the finger can hold goes beyond it. */
@Composable
private fun HandleIcon(rows: Moving<String>, id: String, place: Int) =
    Box(Modifier.size(24.dp).wrapContentSize(unbounded = true)) { Handle(rows, id, place) {} }

@Composable
private fun FolderRow(at: At, folder: Folder) {
    val actions = LocalActions.current
    var open by remember { mutableStateOf(false) }
    Box {
        SettingRow(at, folder.name, stateOf(folder), Design.drawable.folder) { open = true }
        if (open)
            Choices(
                listOf(
                    listOfNotNull(
                        Choice(
                                stringResource(Res.string.choose_again),
                                Design.drawable.folder,
                            ) {
                                actions.sources.addFolder(actions.pick.folder)
                            }
                            .takeIf { folder.state == FolderState.ACCESS_LOST },
                        Choice(
                            stringResource(Res.string.folder_remove),
                            Design.drawable.delete,
                        ) {
                            actions.sources.removeFolder(folder.location)
                        },
                    ),
                ),
                { open = false },
                folder.name,
            )
    }
}

@Composable
private fun stateOf(folder: Folder): String {
    val found = folder.found
    return when (folder.state) {
        FolderState.READY -> trackCount(folder.files)
        FolderState.SCANNING ->
            if (found == null) stringResource(Res.string.folder_scanning)
            else stringResource(Res.string.folder_reading, grouped(folder.files), trackCount(found))
        FolderState.ACCESS_LOST -> stringResource(Res.string.folder_lost)
        FolderState.FAILED -> stringResource(Res.string.folder_failed)
    }
}
