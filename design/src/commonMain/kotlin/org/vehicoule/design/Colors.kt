package org.vehicoule.design

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The colours of the boards, in the official scheme. Colour itself only comes from images. */
internal val LightColors =
    lightColorScheme()
        .with(
            ink = Color.Black,
            on = Color.White,
            sub = Color(0xFF4D4D4D),
            line = Color(0xFF8C8C8C),
            hair = Color(0xFFCFCFCF),
            page = Color.White,
            lift = Color.White,
            soft = Color(0xFFEBEBEB),
            deep = Color(0xFFDCDCDC),
        )

internal val DarkColors =
    darkColorScheme()
        .with(
            ink = Color.White,
            on = Color.Black,
            sub = Color(0xFFB8B8B8),
            line = Color(0xFF7D7D7D),
            hair = Color(0xFF3A3A3A),
            page = Color.Black,
            lift = Color(0xFF1C1C1C),
            soft = Color(0xFF262626),
            deep = Color(0xFF333333),
        )

/**
 * [ink] text and what is chosen, [on] what is written on it, [sub] second text, [line] tracks and
 * outlines, [hair] dividers, [page] the page, [lift] what is laid over it, [soft] quiet buttons and
 * blocks, [deep] the mini player and the strongest blocks.
 */
private fun ColorScheme.with(
    ink: Color,
    on: Color,
    sub: Color,
    line: Color,
    hair: Color,
    page: Color,
    lift: Color,
    soft: Color,
    deep: Color,
) =
    copy(
        primary = ink,
        onPrimary = on,
        primaryContainer = ink,
        onPrimaryContainer = on,
        inversePrimary = on,
        secondary = ink,
        onSecondary = on,
        secondaryContainer = ink,
        onSecondaryContainer = on,
        tertiary = ink,
        onTertiary = on,
        tertiaryContainer = ink,
        onTertiaryContainer = on,
        background = page,
        onBackground = ink,
        surface = page,
        onSurface = ink,
        surfaceVariant = soft,
        onSurfaceVariant = sub,
        surfaceTint = ink,
        inverseSurface = ink,
        inverseOnSurface = on,
        error = ink,
        onError = on,
        errorContainer = soft,
        onErrorContainer = ink,
        outline = line,
        outlineVariant = hair,
        scrim = Color.Black,
        surfaceBright = page,
        surfaceDim = deep,
        surfaceContainerLowest = page,
        surfaceContainerLow = lift,
        surfaceContainer = soft,
        surfaceContainerHigh = soft,
        surfaceContainerHighest = deep,
    )

/** For the buttons that are neither the main action nor chosen. */
object Quiet {
    val button: ButtonColors
        @Composable
        get() =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )

    val icon: IconButtonColors
        @Composable
        get() =
            IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
}
