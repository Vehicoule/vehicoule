package org.vehicoule.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.unit.dp

/**
 * The progress around a play button: the thickness, the gap and the round ends of the official
 * circular indicator, without its wave, on the button's own shape moved outwards. [progress] is
 * read when drawing, never in composition.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayProgress(
    corner: PlayCorner,
    playing: Boolean,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    button: @Composable () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outline
    val stroke = WavyProgressIndicatorDefaults.circularIndicatorStroke
    val gap = WavyProgressIndicatorDefaults.CircularIndicatorTrackGapSize
    // A new drawing only when the progress has moved by a part of a pixel.
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) {
        while (playing) withFrameNanos { step = (progress() * STEPS).toInt() }
        // `playing` cannot change inside this effect: it restarts instead.
    }
    Box(
        modifier.size(corner.size.container + (gap + 4.dp) * 2).drawWithCache {
            val around = Path()
            val piece = Path()
            val measure = PathMeasure()
            val side = corner.size.container.toPx()
            val away = gap.toPx() + stroke.width / 2
            val ends = gap.toPx() + stroke.width
            onDrawBehind {
                around.rewind()
                around.squareAround(
                    Offset(size.width / 2, size.height / 2),
                    side / 2 + away,
                    corner.radius(side) + away,
                )
                measure.setPath(around, forceClosed = true)
                val part = if (step >= 0) progress().coerceIn(0f, 1f) else 0f
                val played = part * measure.length
                if (part == 0f) {
                    drawPath(around, line, style = stroke)
                } else {
                    if (played + ends < measure.length - ends) {
                        piece.rewind()
                        measure.getSegment(played + ends, measure.length - ends, piece)
                        drawPath(piece, line, style = stroke)
                    }
                    piece.rewind()
                    measure.getSegment(0f, played, piece)
                    drawPath(piece, ink, style = stroke)
                }
            }
        },
        Alignment.Center,
    ) {
        button()
    }
}

/** More than the pixels of the longest way around a button. */
private const val STEPS = 4000

/** A square with round corners that starts in the middle of its top side. */
private fun Path.squareAround(center: Offset, half: Float, radius: Float) {
    val box = Rect(center, half)
    val d = radius * 2
    moveTo(center.x, box.top)
    arcTo(Rect(box.right - d, box.top, box.right, box.top + d), 270f, 90f, false)
    arcTo(Rect(box.right - d, box.bottom - d, box.right, box.bottom), 0f, 90f, false)
    arcTo(Rect(box.left, box.bottom - d, box.left + d, box.bottom), 90f, 90f, false)
    arcTo(Rect(box.left, box.top, box.left + d, box.top + d), 180f, 90f, false)
    close()
}
