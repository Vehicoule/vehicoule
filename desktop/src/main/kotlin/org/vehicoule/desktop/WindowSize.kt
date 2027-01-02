package org.vehicoule.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.width
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import dev.nucleusframework.window.tao.TaoMonitors
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Room for the sidebar, the page and the player at its end. */
private val First = DpSize(1200.dp, 800.dp)

/** A window as large as it was left, which [file] remembers, and never larger than the screen. */
@Composable
internal fun rememberWindow(file: File): WindowState {
    val screen = TaoMonitors.primary().workAreaDp()
    val state = rememberWindowState(size = sizeIn(file, DpSize(screen.width, screen.height)))
    LaunchedEffect(state) {
        snapshotFlow { state.size }
            .collectLatest {
                // It moves all the time while it is pulled.
                delay(500.milliseconds)
                withContext(Dispatchers.IO) { keepSize(file, state) }
            }
    }
    return state
}

internal fun keepSize(file: File, state: WindowState) {
    if (state.placement != WindowPlacement.Fullscreen && state.size.isSpecified)
        keepSize(file, state.size)
}

internal fun sizeIn(file: File, screen: DpSize): DpSize {
    val kept =
        try {
            file.readText().split('x').map(String::toInt)
        } catch (_: IOException) {
            null
        } catch (_: NumberFormatException) {
            null
        }
    val size = if (kept?.size == 2) DpSize(kept[0].dp, kept[1].dp) else First
    return DpSize(minOf(size.width, screen.width), minOf(size.height, screen.height))
}

internal fun keepSize(file: File, size: DpSize) {
    try {
        file.writeText("${size.width.value.toInt()}x${size.height.value.toInt()}")
    } catch (_: IOException) {
        // It opens as the time before.
    }
}
