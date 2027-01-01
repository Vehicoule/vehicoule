package org.vehicoule.design

import androidx.compose.ui.geometry.Offset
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

/** The way around the button, which stays the same while only the height of the cover changes. */
class CoverEdge {
    private var made = listOf<Float>()
    private var way = listOf<Offset>()

    internal fun around(middle: Float, half: Float, radius: Float, flow: Float): List<Offset> {
        val asked = listOf(middle, half, radius, flow)
        if (asked != made) {
            way = notch(middle, half, radius, flow)
            made = asked
        }
        return way
    }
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
    edge: CoverEdge,
    density: Density,
    direction: LayoutDirection,
) {
    // Under this, the curve would be smaller than what it is made of.
    if (part < 0.05f) return box(box, corner)
    rewind()
    val side = with(density) { button.size.container.toPx() }
    val gap = with(density) { 8.dp.toPx() }
    val middle = box.width - end - side / 2
    val half = (side / 2 + gap) * part
    val radius = (button.radius(side) + gap) * part
    val flow = with(density) { 24.dp.toPx() } * part
    val cut =
        cut(
            Size(box.width, box.height),
            middle,
            half,
            radius,
            corner,
            flow,
            upper = corner,
            way = edge.around(middle, half, radius, flow),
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
