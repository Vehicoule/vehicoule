package org.vehicoule.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalPlatformPrefetchScheduler
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import dev.nucleusframework.application.DecoratedWindow
import dev.nucleusframework.application.NucleusApplicationScope
import dev.nucleusframework.window.TitleBarPlacement
import dev.nucleusframework.window.WindowScaffold
import dev.nucleusframework.window.macOSLargeCornerRadius
import dev.nucleusframework.window.windowDragArea
import java.io.IOException

/** Room for the system's own buttons, which it centres in this height. */
private val Bar = 52.dp

/**
 * A window without a title bar: the page fills it, and the system's own three buttons lie on top.
 * The page receives the height it must leave free for them. An empty place of that band moves the
 * window.
 */
@OptIn(InternalComposeUiApi::class)
@Composable
internal fun NucleusApplicationScope.AppWindow(
    onClose: () -> Unit,
    state: WindowState = rememberWindowState(),
    onKey: (KeyEvent) -> Boolean = { false },
    content: @Composable (bar: Dp) -> Unit,
) =
    DecoratedWindow(
        onClose,
        state,
        title = "Vehicoule",
        minimumSize = DpSize(640.dp, 480.dp),
        onPreviewKeyEvent = onKey,
    ) {
        WindowScaffold(
            Modifier.macOSLargeCornerRadius(),
            titleBar = { Box(Modifier.fillMaxWidth().height(Bar).windowDragArea()) },
            titleBarPlacement = TitleBarPlacement.Overlay(passThroughToContent = true),
        ) { inside ->
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalPlatformPrefetchScheduler provides remember(scope) { Ahead(scope) },
                LocalUriHandler provides SystemBrowser,
            ) {
                Box(Modifier.redrawnAfterResize().tidiedAtRest()) {
                    content(inside.calculateTopPadding())
                }
            }
        }
    }

/** That of Compose goes through AWT, which this app never starts. */
private object SystemBrowser : UriHandler {
    override fun openUri(uri: String) {
        try {
            ProcessBuilder("open", uri).start()
        } catch (e: IOException) {
            // What Compose says too when nothing can open it.
            throw IllegalArgumentException("Cannot open $uri", e)
        }
    }
}

/**
 * Nucleus 3.0.10 never shows the frame that follows a resize (its issue 1135): what appeared in it,
 * a cover for example, stays missing until something else moves. A few more frames show it.
 */
@Composable
private fun Modifier.redrawnAfterResize(): Modifier {
    val size = LocalWindowInfo.current.containerSize
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(size) { repeat(3) { withFrameNanos { frame++ } } }
    return drawBehind { frame }
}
