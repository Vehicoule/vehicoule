package org.vehicoule.app.pictures

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import coil3.PlatformContext
import coil3.disk.DiskCache
import java.io.File
import okio.Path.Companion.toOkioPath
import org.vehicoule.api.Engine

/** One for the whole app. Without a [folder] of its own, it would share that of other apps. */
fun picturesOf(engine: Engine, folder: File) =
    Pictures(
        PlatformContext.INSTANCE,
        engine.library::cover,
        engine.online.connected,
        DiskCache.Builder().directory(folder.toOkioPath()).build(),
    )

@OptIn(InternalComposeUiApi::class)
fun coverChecks(): Map<String, suspend () -> String> =
    mapOf(
        "Cover" to
            {
                // A window does it. The checks have none.
                registerSkikoComposeImplementation()
                checkCover(PlatformContext.INSTANCE)
            },
    )
