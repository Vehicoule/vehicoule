package org.vehicoule.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable

/** Official Material 3 Expressive with our colours, fonts and continuous corners. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VehicouleTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialExpressiveTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        shapes = SmoothShapes,
        typography = typography(),
        content = content,
    )
