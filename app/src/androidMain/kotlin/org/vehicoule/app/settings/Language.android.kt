package org.vehicoule.app.settings

import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/**
 * Android puts its own language back each time something changes, a screen that turns for example:
 * hence the configuration among the keys. The official components read their words from the context.
 */
@Composable
internal actual fun InLanguage(code: String?, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val ours =
        remember(code, configuration) {
            val system = Resources.getSystem().configuration.locales
            val all =
                if (code == null) system
                // The country stays: a source may give other things elsewhere.
                else LocaleList(
                        Locale.Builder().setLanguage(code).setRegion(system[0].country).build(),
                    )
            LocaleList.setDefault(all)
            if (code == null) null
            else
                // A wrapper, and not a context of its own: the activity is still found behind it.
                ContextThemeWrapper(context, 0).apply {
                    applyOverrideConfiguration(Configuration().apply { setLocales(all) })
                }
        }
    key(code) {
        if (ours == null) content()
        else CompositionLocalProvider(LocalContext provides ours, content)
    }
}
