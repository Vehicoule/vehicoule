package org.vehicoule.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import org.vehicoule.api.Engine
import org.vehicoule.app.catalog.Catalog
import org.vehicoule.app.catalog.StillPage
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.shell.Places
import org.vehicoule.app.shell.Shell
import org.vehicoule.app.shell.rememberPlaces
import org.vehicoule.design.VehicouleTheme

/**
 * The app. Until block 3 its pages are made up and only the test page, reached from the settings,
 * uses the [engine]. [bar] is the height of the window's own buttons on the Mac. [onImage] says
 * when a large image is under the clock of the phone.
 */
@Composable
fun App(
    engine: Engine,
    pick: Pickers,
    checks: Map<String, suspend () -> String>,
    onDownload: () -> Unit = {},
    speed: Map<String, suspend () -> String> = emptyMap(),
    bar: Dp = 0.dp,
    places: Places = rememberPlaces(),
    onImage: (Boolean) -> Unit = {},
) = VehicouleTheme {
    val demo = remember { DemoEngine(samples = true) }
    // Over the app, and gone with the test page in block 6.
    val pages =
        rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) {
            mutableStateListOf("app")
        }
    val back = { if (pages.size > 1) pages.removeAt(pages.lastIndex) }
    NavDisplay(pages, onBack = { back() }) { page ->
        NavEntry(page) {
            when {
                page == "app" -> Shell(demo, places, bar, { pages += "tests" }, onImage)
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
