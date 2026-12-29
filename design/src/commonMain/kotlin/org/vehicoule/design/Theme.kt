package org.vehicoule.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable

/** The official theme as it is. Our tokens (docs/UI.md) come with the sample page of step 3. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VehicouleTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialExpressiveTheme(
        if (dark) darkColorScheme() else expressiveLightColorScheme(),
        content = content,
    )
