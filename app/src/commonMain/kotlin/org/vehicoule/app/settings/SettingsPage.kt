package org.vehicoule.app.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Theme
import org.vehicoule.app.lists.Connected
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.size
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.about
import org.vehicoule.app.res.about_version
import org.vehicoule.app.res.appearance
import org.vehicoule.app.res.as_device
import org.vehicoule.app.res.backup
import org.vehicoule.app.res.backup_never
import org.vehicoule.app.res.content
import org.vehicoule.app.res.folder_count
import org.vehicoule.app.res.language
import org.vehicoule.app.res.language_device
import org.vehicoule.app.res.offline
import org.vehicoule.app.res.plugin_count
import org.vehicoule.app.res.room_limit
import org.vehicoule.app.res.room_used
import org.vehicoule.app.res.settings
import org.vehicoule.app.res.sources
import org.vehicoule.app.res.test_page
import org.vehicoule.app.res.theme
import org.vehicoule.app.res.theme_dark
import org.vehicoule.app.res.theme_dark_short
import org.vehicoule.app.res.theme_device
import org.vehicoule.app.res.theme_device_short
import org.vehicoule.app.res.theme_light
import org.vehicoule.app.res.theme_light_short
import org.vehicoule.app.res.your_data
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.margin
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.appearance
import org.vehicoule.design.res.backup
import org.vehicoule.design.res.download
import org.vehicoule.design.res.info
import org.vehicoule.design.res.plugin

internal const val SETTINGS = "settings"
internal const val APPEARANCE = "$SETTINGS appearance"
internal const val SOURCES = "$SETTINGS sources"
internal const val DOWNLOADS = "$SETTINGS downloads"
internal const val BACKUP = "$SETTINGS backup"
internal const val MORE_PLUGINS = "$SETTINGS plugins"
internal const val ABOUT = "$SETTINGS about"
internal const val LICENCES = "$SETTINGS licences"

/** The settings and the pages they lead to: [page] starts with [SETTINGS]. */
@Composable
internal fun SettingsPages(page: String, onTests: () -> Unit) =
    when (page) {
        APPEARANCE -> AppearancePage()
        SOURCES -> SourcesPage()
        DOWNLOADS -> DownloadsPage()
        BACKUP -> BackupPage()
        MORE_PLUGINS -> MorePluginsPage()
        ABOUT -> AboutPage()
        LICENCES -> LicencesPage()
        else -> if (page.startsWith(LICENCES)) LicencePage(page) else SettingsPage(onTests)
    }

@Composable
private fun SettingsPage(onTests: () -> Unit) {
    val actions = LocalActions.current
    val values by actions.settings.values.collectAsState()
    val plugins by actions.plugins.installed.collectAsState()
    val folders by actions.library.folders.collectAsState()

    OpenedPage(actions.places, stringResource(Res.string.settings)) {
        item("appearance") {
            val theme = stringResource(values.theme.phrase)
            val language = languageName(values.language)
            val same = values.theme == Theme.SYSTEM && values.language == null
            Leading(
                Alone,
                stringResource(Res.string.appearance),
                if (same) stringResource(Res.string.as_device) else "$theme, $language",
                Design.drawable.appearance,
                APPEARANCE,
            )
        }
        group("content", { stringResource(Res.string.content) })
        item("sources") {
            Leading(
                At(0, 2),
                stringResource(Res.string.sources),
                listOf(
                        pluralStringResource(Res.plurals.plugin_count, plugins.size, plugins.size),
                        pluralStringResource(Res.plurals.folder_count, folders.size, folders.size),
                    )
                    .joinToString(),
                Design.drawable.plugin,
                SOURCES,
            )
        }
        item("downloads") {
            val storage by actions.downloads.storage.collectAsState()
            val limit = values.downloadLimitBytes
            Leading(
                At(1, 2),
                stringResource(Res.string.offline),
                listOfNotNull(
                        stringResource(Res.string.room_used, size(storage.usedBytes)),
                        limit?.let { stringResource(Res.string.room_limit, size(it)) },
                    )
                    .joinToString(),
                Design.drawable.download,
                DOWNLOADS,
            )
        }
        group("data", { stringResource(Res.string.your_data) })
        item("backup") {
            val last by actions.settings.lastBackupMs.collectAsState()
            Leading(
                Alone,
                stringResource(Res.string.backup),
                last?.let { moment(it) } ?: stringResource(Res.string.backup_never),
                Design.drawable.backup,
                BACKUP,
            )
        }
        item("about") {
            Leading(
                Alone,
                stringResource(Res.string.about),
                stringResource(Res.string.about_version, version()),
                Design.drawable.info,
                ABOUT,
                Modifier.padding(top = 24.dp),
            )
        }
        // Gone at the end of block 6.
        item("test") {
            SettingRow(
                Alone,
                stringResource(Res.string.test_page),
                leads = true,
                modifier = Modifier.padding(top = 24.dp),
                onClick = onTests,
            )
        }
    }
}

@Composable
private fun Leading(
    at: At,
    name: String,
    detail: String,
    icon: DrawableResource,
    page: String,
    modifier: Modifier = Modifier,
) {
    val places = LocalActions.current.places
    SettingRow(at, name, detail, icon, leads = true, modifier = modifier) { places.open(page) }
}

private val Theme.phrase
    get() =
        when (this) {
            Theme.SYSTEM -> Res.string.theme_device
            Theme.LIGHT -> Res.string.theme_light
            Theme.DARK -> Res.string.theme_dark
        }

@Composable
private fun AppearancePage() {
    val actions = LocalActions.current
    val values by actions.settings.values.collectAsState()
    OpenedPage(actions.places, stringResource(Res.string.appearance)) {
        group("theme", { stringResource(Res.string.theme) }, top = 0.dp)
        item("themes") {
            Connected(
                listOf(
                    Res.string.theme_device_short,
                    Res.string.theme_light_short,
                    Res.string.theme_dark_short,
                ),
                values.theme.ordinal,
                { actions.set { copy(theme = Theme.entries[it]) } },
                Modifier.margin(),
                // As wide as the rows under it.
                BlockWidth,
            )
        }
        group("language", { stringResource(Res.string.language) })
        languages(values.language) { actions.set { copy(language = it) } }
    }
}

private fun LazyListScope.languages(chosen: String?, onChoose: (String?) -> Unit) {
    val all = listOf(null) + LANGUAGES.keys
    items(all.size, { "language ${all[it]}" }) { i ->
        ChoiceRow(At(i, all.size), languageName(all[i]), all[i] == chosen) { onChoose(all[i]) }
    }
}

/** Each in its own language: whoever looks for it can read it. */
internal val LANGUAGES = mapOf("fr" to "Français", "en" to "English")

@Composable
private fun languageName(code: String?) =
    LANGUAGES[code] ?: stringResource(Res.string.language_device)
