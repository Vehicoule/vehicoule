package org.vehicoule.app.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import java.util.Locale

/** The one the app was started in. */
private val system = Locale.getDefault()

@Composable
internal actual fun InLanguage(code: String?, content: @Composable () -> Unit) =
    key(code) {
        remember {
            // The country stays: a source may give other things elsewhere.
            Locale.setDefault(if (code == null) system else Locale.of(code, system.country))
        }
        content()
    }
