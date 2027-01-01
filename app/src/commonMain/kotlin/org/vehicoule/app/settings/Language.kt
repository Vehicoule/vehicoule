package org.vehicoule.app.settings

import androidx.compose.runtime.Composable

/**
 * Shows [content] in the language of this [code], or in that of the device. The texts of Compose
 * only know the language of the whole app: [content] starts again when it changes.
 */
@Composable internal expect fun InLanguage(code: String?, content: @Composable () -> Unit)
