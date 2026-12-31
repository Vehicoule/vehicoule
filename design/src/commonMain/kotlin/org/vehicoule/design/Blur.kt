package org.vehicoule.design

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntSize

/**
 * This picture, blurred once into a small one that is then drawn large. Halved until almost nothing
 * is left of it, then doubled again: each step mixes neighbours, and together they make a soft
 * blur, without an effect to compute on each frame.
 */
fun ImageBitmap.blurred(): ImageBitmap {
    var image = this
    // The longest side: a banner would grow without end otherwise.
    while (maxOf(image.width, image.height) > SMALLEST * 2) image = image.scaled(0.5f)
    repeat(DOUBLED) { image = image.scaled(2f) }
    return image
}

private fun ImageBitmap.scaled(by: Float): ImageBitmap {
    val size =
        IntSize((width * by).toInt().coerceAtLeast(1), (height * by).toInt().coerceAtLeast(1))
    val scaled = ImageBitmap(size.width, size.height)
    val paint = Paint().apply { filterQuality = FilterQuality.Low }
    Canvas(scaled).drawImageRect(this, dstSize = size, paint = paint)
    return scaled
}

private const val SMALLEST = 8
private const val DOUBLED = 4
