package org.vehicoule.design

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A cover that fills its place, with its corners cut once into the picture. Then it is a plain
 * image to draw: no cut to do again on each frame. A plain grey holds its place until then, and
 * when there is none.
 */
@Composable
fun Cover(image: ImageBitmap?, shape: Shape, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    var place by remember { mutableStateOf(IntSize.Zero) }
    val direction = LocalLayoutDirection.current
    // Never the picture of another cover, even while this one is being cut.
    var ready by remember(image) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(image, shape, place, density, direction) {
        if (image != null && place.width > 0 && place.height > 0)
            ready = withContext(Dispatchers.Default) { image.cut(place, shape, density, direction) }
    }
    val ground = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier
            .onSizeChanged { place = it }
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                onDrawBehind {
                    val image = ready
                    if (image != null) drawImage(image) else drawOutline(outline, ground)
                }
            },
    )
}

/** What is seen of a picture drawn at this [scale] in a place of this [size]: never nothing. */
fun seen(size: Size, scale: Float) =
    IntSize(
        (size.width / scale).toInt().coerceAtLeast(1),
        (size.height / scale).toInt().coerceAtLeast(1),
    )

/** The middle of this picture, in the [shape] and the exact size of its [place]. */
fun ImageBitmap.cut(
    place: IntSize,
    shape: Shape,
    density: Density,
    direction: LayoutDirection,
): ImageBitmap {
    val cut = ImageBitmap(place.width, place.height)
    val size: Size = place.toSize()
    val outline =
        Path().apply {
            addOutline(shape.createOutline(size, direction, density))
        }
    // The middle of the picture, in the proportions of the place.
    val scale = maxOf(size.width / width, size.height / height)
    val seen = seen(size, scale)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(cut), size) {
        clipPath(outline) {
            drawImage(
                this@cut,
                IntOffset((width - seen.width) / 2, (height - seen.height) / 2),
                seen,
                dstSize = place,
                filterQuality = FilterQuality.High,
            )
        }
    }
    return cut
}
