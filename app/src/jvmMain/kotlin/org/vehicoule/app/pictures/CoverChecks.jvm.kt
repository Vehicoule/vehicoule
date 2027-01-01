package org.vehicoule.app.pictures

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import coil3.PlatformContext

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
