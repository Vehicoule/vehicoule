package org.vehicoule.app

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import org.jetbrains.compose.resources.getString
import org.vehicoule.api.Engine
import org.vehicoule.api.Theme
import org.vehicoule.app.catalog.Catalog
import org.vehicoule.app.catalog.StillPage
import org.vehicoule.app.lists.Actions
import org.vehicoule.app.lists.rememberActions
import org.vehicoule.app.pictures.Pictures
import org.vehicoule.app.settings.InLanguage
import org.vehicoule.app.shell.Places
import org.vehicoule.app.shell.Saying
import org.vehicoule.app.shell.Shell
import org.vehicoule.app.shell.rememberPlaces
import org.vehicoule.design.VehicouleTheme

/**
 * The app, on its [engine]. The test page is reached from the settings. [bar] is the height of the
 * window's own buttons on the Mac. [onDark] says whether the page is dark, and what is under the
 * clock of the phone: a large image may be there. [onDownload] says that one was asked for.
 */
@Composable
fun App(
    engine: Engine,
    pictures: Pictures,
    pick: Pickers,
    checks: Map<String, suspend () -> String>,
    onDownload: () -> Unit = {},
    speed: Map<String, suspend () -> String> = emptyMap(),
    bar: Dp = 0.dp,
    places: Places = rememberPlaces(engine.library),
    onDark: (clock: Boolean, page: Boolean) -> Unit = { _, _ -> },
) {
    // Before that everything is empty, which would look like a first launch.
    var ready by remember(engine) { mutableStateOf(false) }
    LaunchedEffect(engine) {
        engine.ready()
        ready = true
    }
    val settings by engine.settings.values.collectAsState()
    val dark =
        when (settings.theme) {
            Theme.SYSTEM -> isSystemInDarkTheme()
            Theme.LIGHT -> false
            Theme.DARK -> true
        }
    var image by remember { mutableStateOf(false) }
    LaunchedEffect(image, dark) { onDark(image || dark, dark) }
    VehicouleTheme(dark) {
        if (!ready)
            return@VehicouleTheme Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim),
            )
        // Above the language, which starts the screens again: what is under way goes on.
        val saying = remember { Saying() }
        val actions =
            rememberActions(engine, places, pick, onDownload) { what, then ->
                saying.say(getString(what), then?.let { getString(it) })
            }
        InLanguage(settings.language) {
            Pages(engine, pictures, pick, checks, onDownload, speed, bar, actions, saying) {
                image = it
            }
        }
    }
}

@Composable
private fun Pages(
    engine: Engine,
    pictures: Pictures,
    pick: Pickers,
    checks: Map<String, suspend () -> String>,
    onDownload: () -> Unit,
    speed: Map<String, suspend () -> String>,
    bar: Dp,
    actions: Actions,
    saying: Saying,
    onImage: (Boolean) -> Unit,
) {
    // Over the app, and gone with the test page in block 6.
    val pages =
        rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) {
            mutableStateListOf("app")
        }
    val back = { if (pages.size > 1) pages.removeAt(pages.lastIndex) }
    NavDisplay(pages, onBack = { back() }) { page ->
        NavEntry(page) {
            when {
                page == "app" ->
                    Shell(
                        engine,
                        pictures,
                        actions,
                        saying,
                        bar,
                        { pages += "tests" },
                        onImage,
                    )
                page == "still" -> StillPage()
                page.startsWith("catalog") ->
                    Catalog(
                        page.removePrefix("catalog").toIntOrNull(),
                        onOpen = { pages += "catalog$it" },
                        onBack = { back() },
                        bar,
                    )
                else ->
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.padding(top = bar)) {
                            Tests(engine, pick, checks, onDownload, speed) { pages += it }
                        }
                    }
            }
        }
    }
}
