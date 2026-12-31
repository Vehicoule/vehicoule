package org.vehicoule.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.sqrt

/**
 * The shape of a full-width cover whose lower edge goes around a play button. The middle of the
 * button is on that edge, at [end] from the right. [top] rounds the upper corners of a cover that
 * does not touch the edges of the window.
 */
@Composable
fun rememberCoverCut(button: PlayCorner, end: Dp, top: Dp = 0.dp): Shape =
    remember(button, end, top) { CoverCut(button, end, top) }

private class CoverCut(
    private val button: PlayCorner,
    private val end: Dp,
    private val top: Dp,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        with(density) {
            val side = button.size.container.toPx()
            Outline.Generic(
                cut(
                    size,
                    middle = size.width - end.toPx() - side / 2,
                    half = side / 2 + 8.dp.toPx(),
                    radius = button.radius(side) + 8.dp.toPx(),
                    corner = 32.dp.toPx(),
                    flow = 24.dp.toPx(),
                    upper = top.toPx(),
                ),
            )
        }
}

/**
 * [middle], [half] and [radius] are the button with its gap. [corner] rounds the cover, [flow] is
 * the curve that leads from the button back to the lower edge. Only arcs that touch each other
 * without an angle.
 */
internal fun cut(
    size: Size,
    middle: Float,
    half: Float,
    radius: Float,
    corner: Float,
    flow: Float,
    upper: Float = 0f,
): Path {
    val top = size.height - half
    val around = Offset(middle - half + radius, top + radius)
    val back = turnBack(around, radius, flow, size.height)
    val lean = asin(((around.y - back.y) / (radius + flow)).coerceAtLeast(0f))
    val angle = 180 + lean * 180 / PI.toFloat()
    return Path().apply {
        moveTo(0f, upper)
        arcTo(Rect(Offset(upper, upper), upper), 180f, 90f, false)
        arcTo(Rect(Offset(size.width - upper, upper), upper), 270f, 90f, false)
        lineTo(size.width, top - corner)
        arcTo(Rect(Offset(size.width - corner, top - corner), corner), 0f, 90f, false)
        arcTo(Rect(around, radius), 270f, angle - 270, false)
        arcTo(Rect(back, flow), angle - 180, 270 - angle, false)
        arcTo(Rect(Offset(corner, size.height - corner), corner), 90f, 90f, false)
        close()
    }
}

/**
 * The middle of the curve that touches the [bottom] edge and, above the middle of the arc [around]
 * the button, that arc; below, the straight side.
 */
internal fun turnBack(around: Offset, radius: Float, flow: Float, bottom: Float): Offset {
    val far = radius + flow
    val down = (bottom - flow - around.y).coerceAtMost(0f)
    return Offset(around.x - sqrt(far * far - down * down), bottom - flow)
}
