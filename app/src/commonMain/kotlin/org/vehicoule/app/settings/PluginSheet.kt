package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Ability
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.PluginInfo
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.Sheet
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.ability_browse
import org.vehicoule.app.res.ability_lyrics
import org.vehicoule.app.res.ability_open
import org.vehicoule.app.res.ability_radio
import org.vehicoule.app.res.ability_search
import org.vehicoule.app.res.cancel
import org.vehicoule.app.res.plugin_abilities
import org.vehicoule.app.res.plugin_back
import org.vehicoule.app.res.plugin_from
import org.vehicoule.app.res.plugin_from_file
import org.vehicoule.app.res.plugin_host_new
import org.vehicoule.app.res.plugin_hosts
import org.vehicoule.app.res.plugin_hosts_none
import org.vehicoule.app.res.plugin_install
import org.vehicoule.app.res.plugin_remove
import org.vehicoule.app.res.plugin_sees
import org.vehicoule.app.res.plugin_sees_nothing
import org.vehicoule.app.res.plugin_update
import org.vehicoule.app.res.plugin_version
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.design.Controls
import org.vehicoule.design.Quiet
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.check
import org.vehicoule.design.res.globe
import org.vehicoule.design.res.lock

/** What [plugin] may do, before it is installed. */
@Composable
internal fun OfferedSheet(plugin: AvailablePlugin, onClose: () -> Unit) {
    val sources = LocalActions.current.sources
    Panel(
        plugin.info.name,
        onClose,
        Act(stringResource(Res.string.plugin_install)) { sources.install(plugin) },
        listOf(Act(stringResource(Res.string.cancel)) {}),
    ) {
        About(plugin.info, plugin.catalogue)
    }
}

/** The same once it is there. An update that asks for more hosts shows them, and waits here. */
@Composable
internal fun InstalledSheet(plugin: InstalledPlugin, onClose: () -> Unit) {
    val sources = LocalActions.current.sources
    val id = plugin.info.id
    val update = plugin.update
    Panel(
        plugin.info.name,
        onClose,
        update?.let { Act(stringResource(Res.string.plugin_update)) { sources.install(it) } },
        listOfNotNull(
            plugin.previous?.let {
                Act(stringResource(Res.string.plugin_back, it)) { sources.goBack(id, it) }
            },
            Act(stringResource(Res.string.plugin_remove)) { sources.remove(id) },
        ),
    ) {
        val before = plugin.info.hosts
        // Those of today stay in sight: the update may not be wanted.
        val shown = update?.info?.let { it.copy(hosts = (before + it.hosts).distinct()) }
        About(shown ?: plugin.info, plugin.catalogue, before.toSet())
    }
}

private class Act(val name: String, val onClick: () -> Unit)

/**
 * Something to read, and what can be done about it: a sheet on a phone, a dialog on a computer.
 * [main] is the filled button. Each of them closes it first: what is shown may go away with it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Panel(
    title: String,
    onClose: () -> Unit,
    main: Act?,
    others: List<Act>,
    content: @Composable () -> Unit,
) {
    if (LocalFrame.current.wide) {
        fun button(act: Act) = {
            onClose()
            act.onClick()
        }
        return AlertDialog(
            onClose,
            {
                if (main != null)
                    Button(button(main), Controls.button()) {
                        Text(main.name)
                    }
            },
            dismissButton = {
                for (act in others) TextButton(button(act), Controls.button()) { Text(act.name) }
            },
            title = { Text(title) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        )
    }
    var chosen by remember { mutableStateOf<Act?>(null) }
    val closed: () -> Unit = {
        onClose()
        chosen?.let { it.onClick() }
    }
    Sheet(closed, title) { close ->
        fun button(act: Act) = {
            chosen = act
            close()
        }
        Column(
            Modifier.padding(horizontal = 16.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            content()
            if (main != null)
                Button(
                    button(main),
                    Controls.button(),
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Text(main.name)
                }
            for (act in others) FilledTonalButton(
                button(act),
                Controls.button(),
                Modifier.fillMaxWidth(),
                colors = Quiet.button,
            ) {
                Text(act.name)
            }
        }
    }
}

@Composable
private fun About(plugin: PluginInfo, catalogue: String?, before: Set<String>? = null) {
    val catalogues = LocalActions.current.plugins.catalogues.value
    val from =
        if (catalogue == null) stringResource(Res.string.plugin_from_file)
        else
            stringResource(
                Res.string.plugin_from,
                catalogues.find { it.url == catalogue }?.name ?: catalogue,
            )
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            stringResource(Res.string.plugin_version, plugin.version) + ", " + from,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        plugin.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        val abilities = abilitiesOf(plugin)
        if (abilities.isNotEmpty())
            Fact(Design.drawable.check, Res.string.plugin_abilities, listOf(abilities))
        Fact(
            Design.drawable.globe,
            Res.string.plugin_hosts,
            plugin.hosts
                .map {
                    if (before != null && it !in before)
                        stringResource(Res.string.plugin_host_new, it)
                    else it
                }
                .ifEmpty { listOf(stringResource(Res.string.plugin_hosts_none)) },
        )
        Fact(
            Design.drawable.lock,
            Res.string.plugin_sees,
            listOf(stringResource(Res.string.plugin_sees_nothing)),
        )
    }
}

@Composable
private fun Fact(icon: DrawableResource, title: StringResource, lines: List<String>) {
    val name = stringResource(title)
    Row(
        // Read as one sentence.
        Modifier.clearAndSetSemantics { contentDescription = "$name ${lines.joinToString()}" },
        Arrangement.spacedBy(16.dp),
    ) {
        RowIcon(icon)
        Column {
            Text(name, style = MaterialTheme.typography.titleSmall)
            for (line in lines) Text(
                line,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** In words: "Search, play, lyrics". */
@Composable
internal fun abilitiesOf(plugin: PluginInfo): String {
    val names =
        plugin.abilities.sorted().mapNotNull {
            when (it) {
                Ability.SEARCH -> Res.string.ability_search
                Ability.BROWSE -> Res.string.ability_browse
                Ability.RADIO -> Res.string.ability_radio
                Ability.OPEN -> Res.string.ability_open
                Ability.LYRICS -> Res.string.ability_lyrics
                // What a page shows is not something one looks for in a plugin.
                Ability.DETAILS -> null
            }
        }
    return names
        .map { stringResource(it) }
        .joinToString()
        .lowercase()
        .replaceFirstChar(Char::uppercase)
}
