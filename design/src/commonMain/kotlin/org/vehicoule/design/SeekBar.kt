package org.vehicoule.design

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val BeforeThumb = 9.dp
private val AfterThumb = 5.dp

private data class Sought(val from: Float, val to: Float)

/**
 * The official slider with the official wavy indicator as its track. [position] goes from 0 to 1
 * and is asked on each frame while [playing]; the finger wins until it is lifted.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeekBar(
    position: () -> Float,
    playing: Boolean,
    onSeek: (Float) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** What a screen reader says of a position. */
    said: (Float) -> String = { "${(it * 100).toInt()} %" },
    onHeld: (Float?) -> Unit = {},
) {
    val state = remember { SliderState(position()) }
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    var held by remember { mutableStateOf(false) }
    var sought by remember { mutableStateOf<Sought?>(null) }
    var width by remember { mutableIntStateOf(0) }
    val current by rememberUpdatedState(position)

    LaunchedEffect(held, sought) {
        if (held) return@LaunchedEffect
        // The player answers a little later: the thumb waits where the finger left it.
        sought?.let { (from, to) ->
            val _ =
                withTimeoutOrNull(1_000) {
                    // Nearer to where it goes than to where it was, however short the way.
                    snapshotFlow { current() }.first { abs(it - to) <= abs(it - from) }
                }
            // It starts again from here.
            sought = null
            onHeld(null)
        }
    }
    LaunchedEffect(playing, held, sought) {
        if (held || sought != null) return@LaunchedEffect
        if (!playing) {
            snapshotFlow { current() }.collect { state.value = it }
        } else {
            while (true) withFrameNanos {
                // Half a pixel at least: no work for a movement nobody can see.
                // The frame that comes just before this stops: the thumb is already elsewhere.
                if (held || sought != null) return@withFrameNanos
                val now = current()
                if (abs(now - state.value) * width >= 0.5f) state.value = now
            }
        }
    }

    val speak by rememberUpdatedState(said)
    // It changes with its words, not on each frame.
    val words by remember { derivedStateOf { speak(state.value) } }
    val colors = MaterialTheme.colorScheme
    val away = with(LocalDensity.current) { BeforeThumb.toPx() }
    val (thick, thin) =
        with(LocalDensity.current) {
            Stroke(5.dp.toPx(), cap = StrokeCap.Round) to Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        }
    Slider(
        state,
        onValueChange = {
            held = true
            state.value = it
            onHeld(it)
        },
        modifier
            .onSizeChanged { width = it.width }
            .semantics {
                contentDescription = label
                stateDescription = words
            },
        enabled = enabled,
        onValueChangeFinished = {
            val from = current()
            onSeek(state.value)
            sought = Sought(from, state.value)
            held = false
        },
        interactionSource = interactions,
        thumb = {
            SliderDefaults.Thumb(interactions, thumbSize = DpSize(4.dp, 28.dp))
        },
        track = {
            LinearWavyProgressIndicator(
                // What is played stops before the thumb, what is left starts after it.
                progress = {
                    (it.coercedValueAsFraction - away / width.coerceAtLeast(1)).coerceAtLeast(0f)
                },
                Modifier.fillMaxWidth(),
                trackColor = colors.outline,
                stroke = thick,
                trackStroke = thin,
                gapSize = BeforeThumb + AfterThumb,
                stopSize = 0.dp,
                amplitude = { if (playing && !dragged) 1f else 0f },
            )
        },
    )
}
