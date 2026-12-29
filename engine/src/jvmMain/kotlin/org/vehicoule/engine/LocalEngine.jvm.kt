package org.vehicoule.engine

import java.io.File
import java.util.Locale as SystemLocale
import kotlinx.coroutines.CoroutineScope
import org.vehicoule.engine.plugins.Locale

/** The engine of Android and of the desktop, with its library in [folder]. */
fun localEngine(folder: File, device: Device, scope: CoroutineScope): LocalEngine {
    folder.mkdirs()
    return LocalEngine(
        Database(File(folder, "library.db").path),
        device,
        Ed25519,
        { SystemLocale.getDefault().run { Locale(language, country) } },
        System::currentTimeMillis,
        scope,
    )
}
