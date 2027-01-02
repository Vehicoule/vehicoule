package org.vehicoule.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.app.lists.Loading
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.plugin_hosts_none
import org.vehicoule.app.res.plugin_install
import org.vehicoule.app.res.plugin_installing
import org.vehicoule.app.res.welcome
import org.vehicoule.app.res.welcome_folder
import org.vehicoule.app.res.welcome_folder_why
import org.vehicoule.app.res.welcome_hosts
import org.vehicoule.app.res.welcome_install
import org.vehicoule.app.res.welcome_later
import org.vehicoule.app.res.welcome_sources
import org.vehicoule.app.res.welcome_sources_none
import org.vehicoule.app.res.welcome_sources_title
import org.vehicoule.app.res.welcome_sources_why
import org.vehicoule.app.res.welcome_why
import org.vehicoule.app.shell.BackButton
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.blockColors
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.sheet
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.folder
import org.vehicoule.design.res.plugin

/**
 * The first launch: two doors, and a way past both. Nothing is asked of the network before the
 * second one is opened.
 */
@Composable
internal fun WelcomePage(onDone: () -> Unit) {
    val actions = LocalActions.current
    val sources = actions.sources
    var online by rememberSaveable { mutableStateOf(false) }
    if (online) return WelcomeSources({ online = false }, onDone)
    Step(
        stringResource(Res.string.welcome),
        stringResource(Res.string.welcome_why),
        foot = { Later(onDone) },
    ) {
        DoorsIn {
            // Nothing to tick: the page of the settings takes an address or a file.
            if (actions.plugins.catalogues.value.isEmpty()) {
                onDone()
                actions.places.open(MORE_PLUGINS)
            } else online = true
        }
    }
}

/** What an empty app can be filled with: at its first launch, and on a Home with nothing. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DoorsIn(onSources: () -> Unit) {
    val actions = LocalActions.current
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        SettingRow(
            At(0, 2),
            stringResource(Res.string.welcome_folder),
            stringResource(Res.string.welcome_folder_why),
            Design.drawable.folder,
            leads = true,
        ) {
            actions.sources.addFolder(actions.pick.folder)
        }
        SettingRow(
            At(1, 2),
            stringResource(Res.string.welcome_sources),
            stringResource(Res.string.welcome_sources_why),
            Design.drawable.plugin,
            leads = true,
            onClick = onSources,
        )
    }
}

/** What the catalogues offer, the recommended ones ticked, each with the hosts it contacts. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WelcomeSources(onBack: () -> Unit, onDone: () -> Unit) {
    val sources = LocalActions.current.sources
    LaunchedEffect(Unit) { sources.look() }
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None)) { onBack() }
    val available = sources.available
    val offered = available?.newOnes(emptyList()).orEmpty()
    // Those that were touched: the others are as recommended.
    var turned by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun ticked(plugin: AvailablePlugin) = plugin.recommended != (plugin.info.id in turned)
    val chosen = offered.filter(::ticked)
    val busy = sources.installing.isNotEmpty()
    Step(
        stringResource(Res.string.welcome_sources_title),
        null,
        onBack,
        foot = {
            if (offered.isNotEmpty())
                Button(
                    { sources.install(chosen, onDone) },
                    Controls.button(),
                    Modifier.margin().fillMaxWidth(),
                    enabled = chosen.isNotEmpty() && !busy,
                ) {
                    val installing = stringResource(Res.string.plugin_installing)
                    if (busy)
                        LoadingIndicator(
                            Modifier.size(24.dp).semantics { contentDescription = installing },
                            MaterialTheme.colorScheme.onSurface,
                        )
                    else
                        Text(
                            if (chosen.isEmpty()) stringResource(Res.string.plugin_install)
                            else
                                pluralStringResource(
                                    Res.plurals.welcome_install,
                                    chosen.size,
                                    chosen.size,
                                ),
                        )
                }
            Later(onDone)
        },
    ) {
        offered.forEachIndexed { i, plugin ->
            Offered(At(i, offered.size), plugin, ticked(plugin), !busy) {
                val id = plugin.info.id
                turned = if (id in turned) turned - id else turned + id
            }
        }
        if (available == null || sources.looking) return@Step Loading()
        if (available.problems.isNotEmpty()) Silent(available.problems, sources::look)
        else if (offered.isEmpty())
            Text(
                stringResource(Res.string.welcome_sources_none),
                Modifier.margin().semantics { liveRegion = LiveRegionMode.Polite },
                MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Offered(
    at: At,
    plugin: AvailablePlugin,
    ticked: Boolean,
    enabled: Boolean,
    onTick: (Boolean) -> Unit,
) =
    SegmentedListItem(
        ticked,
        onTick,
        at.shapes,
        Modifier.block(),
        enabled = enabled,
        trailingContent = { Checkbox(ticked, null, enabled = enabled) },
        supportingContent = {
            Column {
                Text(plugin.info.description ?: abilitiesOf(plugin.info))
                val hosts = plugin.info.hosts
                Text(
                    if (hosts.isEmpty()) stringResource(Res.string.plugin_hosts_none)
                    else stringResource(Res.string.welcome_hosts, hosts.joinToString()),
                )
            }
        },
        colors = blockColors(),
    ) {
        Text(plugin.info.name, style = MaterialTheme.typography.bodyLargeEmphasized)
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Later(onDone: () -> Unit) =
    TextButton(onDone, Controls.button(), Modifier.margin().fillMaxWidth()) {
        Text(
            stringResource(Res.string.welcome_later),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }

/**
 * The title on grey and the rest on our sheet, as every page. What goes on is at the bottom, or
 * after the rest where there is little height: everything can always be reached.
 */
@Composable
private fun Step(
    title: String,
    why: String?,
    onBack: (() -> Unit)? = null,
    foot: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) =
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        val sides = WindowInsets.safeDrawing
        val low = maxHeight < 560.dp || LocalDensity.current.fontScale > 1.3f
        val bar = LocalFrame.current.bar
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.background(MaterialTheme.colorScheme.surfaceDim)
                        .fillMaxWidth()
                        .wrapContentWidth()
                        .windowInsetsPadding(sides.only(WindowInsetsSides.Top))
                        .padding(top = bar, bottom = 24.dp)
                        .widthIn(max = Widest)
                        .fillMaxWidth(),
                    Arrangement.spacedBy(12.dp),
                ) {
                    if (onBack != null)
                        Box(Modifier.padding(start = 4.dp, top = 12.dp)) { BackButton(onBack) }
                    Text(
                        title,
                        Modifier.margin()
                            .padding(top = if (onBack == null) 56.dp else 0.dp)
                            .semantics { heading() },
                        style = MaterialTheme.typography.displaySmall,
                    )
                    if (why != null)
                        Text(why, Modifier.margin(), style = MaterialTheme.typography.bodyLarge)
                }
                Column(
                    Modifier.fillMaxWidth().sheet(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        Modifier.padding(vertical = 24.dp).widthIn(max = Widest),
                        Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                        Alignment.CenterHorizontally,
                        content,
                    )
                    if (low) Foot(foot)
                }
            }
            if (!low) Foot(foot)
        }
    }

@Composable
private fun Foot(content: @Composable () -> Unit) =
    Column(
        Modifier.widthIn(max = Widest)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(vertical = 12.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        content()
    }

private val Widest = 560.dp
