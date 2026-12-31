package org.vehicoule.design

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline

/**
 * Gives this [shape] to something laid on a plain [ground], by drawing the ground over what sticks
 * out. A real cut would be done again for each thing inside, on each frame of a scroll: it is what
 * costs the most.
 */
fun Modifier.trim(shape: Shape, ground: Color) = drawWithCache {
    val outside =
        Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(size.toRect())
            addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache))
        }
    onDrawWithContent {
        drawContent()
        drawPath(outside, ground)
    }
}
