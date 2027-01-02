package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Available
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.Problem
import org.vehicoule.app.browse.Less
import org.vehicoule.app.lists.Asked
import org.vehicoule.app.lists.Choice
import org.vehicoule.app.lists.Choices
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.NameChoice
import org.vehicoule.app.lists.loading
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.add
import org.vehicoule.app.res.add_plugin
import org.vehicoule.app.res.catalogue_add
import org.vehicoule.app.res.catalogue_remove
import org.vehicoule.app.res.catalogues
import org.vehicoule.app.res.catalogues_none
import org.vehicoule.app.res.plugin_all_there
import org.vehicoule.app.res.plugin_installing
import org.vehicoule.app.res.plugin_of_file
import org.vehicoule.app.res.plugins_offered
import org.vehicoule.app.res.problem_offline
import org.vehicoule.app.res.silent_sources
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.margin
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.delete
import org.vehicoule.design.res.file
import org.vehicoule.design.res.globe
import org.vehicoule.design.res.plugin

/** What can be added: from the catalogues, which are asked when this page opens, or from a file. */
@Composable
internal fun MorePluginsPage() {
    val actions = LocalActions.current
    val sources = actions.sources
    val installed by actions.plugins.installed.collectAsState()
    val catalogues by actions.plugins.catalogues.collectAsState()
    val scope = rememberCoroutineScope()
    var offered by remember { mutableStateOf<AvailablePlugin?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { sources.look() }

    OpenedPage(actions.places, stringResource(Res.string.add_plugin)) {
        val available = sources.available
        val new = available?.newOnes(installed).orEmpty()
        group("offered", { stringResource(Res.string.plugins_offered) }, top = 0.dp)
        items(new.size, { "offered ${new[it].info.id}" }) { i ->
            val plugin = new[i]
            SettingRow(
                At(i, new.size),
                plugin.info.name,
                if (plugin.info.id in sources.installing)
                    stringResource(Res.string.plugin_installing)
                else plugin.info.description ?: abilitiesOf(plugin.info),
                Design.drawable.plugin,
                leads = true,
            ) {
                offered = plugin
            }
        }
        if (available == null || sources.looking) loading()
        else {
            if (available.problems.isNotEmpty())
                item("silent") { Silent(available.problems, sources::look) }
            else if (new.isEmpty())
                item("none") {
                    Said(
                        stringResource(
                            if (catalogues.isEmpty()) Res.string.catalogues_none
                            else Res.string.plugin_all_there,
                        ),
                    )
                }
        }

        group("catalogues", { stringResource(Res.string.catalogues) })
        items(catalogues.size, { "catalogue ${catalogues[it].url}" }) { i ->
            CatalogueRow(At(i, catalogues.size + 2), catalogues[i])
        }
        item("add catalogue") {
            Box {
                SettingRow(
                    At(catalogues.size, catalogues.size + 2),
                    stringResource(Res.string.catalogue_add),
                    icon = Design.drawable.add,
                ) {
                    adding = true
                }
                if (adding)
                    NameChoice(
                        stringResource(Res.string.catalogue_add),
                        stringResource(Res.string.add),
                        sources.address,
                        { adding = false },
                        Asked.ADDRESS,
                        onDone = sources::addCatalogue,
                    )
            }
        }
        item("file") {
            SettingRow(
                At(catalogues.size + 1, catalogues.size + 2),
                stringResource(Res.string.plugin_of_file),
                icon = Design.drawable.file,
            ) {
                scope.launch {
                    val read = actions.pick.file()?.let { sources.read(it) }
                    // Another one may have been opened meanwhile: it is not replaced under the eye.
                    if (offered == null) offered = read
                }
            }
        }
    }
    offered?.let { OfferedSheet(it) { offered = null } }
}

/** The recommended ones first. One that is there already is updated from its own page. */
internal fun Available.newOnes(installed: List<InstalledPlugin>): List<AvailablePlugin> {
    val there = installed.mapTo(HashSet()) { it.info.id }
    return plugins
        .filter { it.info.id !in there }
        .distinctBy { it.info.id }
        .sortedByDescending { it.recommended }
}

private fun List<Catalogue>.nameOf(url: String) = find { it.url == url }?.name ?: url

/** The catalogues that did not answer, or that there is no network for any. */
@Composable
internal fun Silent(problems: Map<String, Problem>, onAgain: () -> Unit) {
    val catalogues by LocalActions.current.plugins.catalogues.collectAsState()
    Less(
        if (problems.values.all { it == Problem.OFFLINE })
            stringResource(Res.string.problem_offline)
        else
            pluralStringResource(
                Res.plurals.silent_sources,
                problems.size,
                problems.keys.joinToString { catalogues.nameOf(it) },
            ),
        again = onAgain,
    )
}

@Composable
private fun Said(what: String) =
    Text(
        what,
        Modifier.margin().padding(vertical = 8.dp).semantics {
            liveRegion = LiveRegionMode.Polite
        },
        MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )

@Composable
private fun CatalogueRow(at: At, catalogue: Catalogue) {
    val sources = LocalActions.current.sources
    var open by remember { mutableStateOf(false) }
    Box {
        SettingRow(
            at,
            catalogue.name,
            catalogue.url,
            Design.drawable.globe,
            onClick = { open = true }.takeIf { !catalogue.ours },
        )
        if (open)
            Choices(
                listOf(
                    listOf(
                        Choice(
                            stringResource(Res.string.catalogue_remove),
                            Design.drawable.delete,
                        ) {
                            sources.removeCatalogue(catalogue.url)
                        },
                    ),
                ),
                { open = false },
                catalogue.name,
            )
    }
}
