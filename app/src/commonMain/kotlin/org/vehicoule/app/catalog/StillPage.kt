package org.vehicoule.app.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** One square that moves on an empty page: what a frame costs before we draw anything. */
@Composable
fun StillPage() {
    var time by remember { mutableLongStateOf(0) }
    LaunchedEffect(Unit) { while (true) withFrameMillis { time = it } }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background), Alignment.Center) {
        Box(
            Modifier.graphicsLayer { translationX = (time % 1000 - 500) / 5f }
                .size(48.dp)
                .background(colors.primary),
        )
    }
}
