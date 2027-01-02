package org.vehicoule.app.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.take_out

/**
 * A row that a finger pushes out of its list, towards the start: the other way is the back gesture
 * of the phone. Its menu does the same.
 */
@Composable
internal fun Leaving(onTakeOut: () -> Unit, modifier: Modifier, row: @Composable () -> Unit) {
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    // Never saved: a row that comes back pushed away would be taken out again.
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onTakeOut)
    val colors = MaterialTheme.colorScheme
    SwipeToDismissBox(
        state,
        {
            // Nothing of it is there before the finger moves.
            if (state.dismissDirection != SwipeToDismissBoxValue.Settled)
                Box(
                    Modifier.fillMaxSize()
                        .background(colors.surfaceContainerHighest, MaterialTheme.shapes.large)
                        .padding(end = 16.dp),
                    Alignment.CenterEnd,
                ) {
                    Icon(painterResource(Design.drawable.take_out), null, tint = colors.onSurface)
                }
        },
        modifier,
        enableDismissFromStartToEnd = false,
        onDismiss = {
            latest()
            scope.launch {
                // Only still there when it could not be taken out: it comes back.
                delay(2.seconds)
                state.reset()
            }
        },
    ) {
        Box(
            Modifier.drawBehind {
                if (state.dismissDirection != SwipeToDismissBoxValue.Settled)
                    drawRect(colors.surface)
            },
        ) {
            row()
        }
    }
}
