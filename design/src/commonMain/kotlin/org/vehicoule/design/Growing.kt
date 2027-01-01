package org.vehicoule.design

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// The player while it grows: its shapes are not those of a component at rest, and are made again on
// each frame of that movement only.

/** A box with our corners, [upper] and [lower] ones. */
fun Path.box(box: Rect, upper: Float, lower: Float = upper) {
    rewind()
    smoothRectangle(box, upper, upper, lower, lower)
}

/**
 * A cover on its way to the full width. Its edge starts to go around the [button], [end] away from
 * its end side, in the last part of the way: [part] is 1 when it does so completely.
 */
fun Path.growingCover(
    box: Rect,
    corner: Float,
    button: PlayCorner,
    end: Float,
    part: Float,
    density: Density,
    direction: LayoutDirection,
) {
    // Under this, the curve would be smaller than what it is made of.
    if (part < 0.05f) return box(box, corner)
    rewind()
    val side = with(density) { button.size.container.toPx() }
    val gap = with(density) { 8.dp.toPx() }
    val cut =
        cut(
            Size(box.width, box.height),
            middle = box.width - end - side / 2,
            half = (side / 2 + gap) * part,
            radius = (button.radius(side) + gap) * part,
            corner = corner,
            flow = with(density) { 24.dp.toPx() } * part,
            upper = corner,
        )
    cut.transform(
        Matrix().apply {
            translate(box.left, box.top)
            if (direction == LayoutDirection.Rtl) {
                translate(x = box.width)
                scale(x = -1f)
            }
        },
    )
    addPath(cut)
}
