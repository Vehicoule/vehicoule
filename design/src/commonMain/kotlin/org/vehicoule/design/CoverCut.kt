package org.vehicoule.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The shape of a full-width cover whose lower edge goes around a play button. The middle of the
 * button is on that edge, at [end] from the end side, or in the middle of it without [end]. [top]
 * rounds the upper corners of a cover that does not touch the edges of the window. [gap] is around
 * the button, [foot] is how much room the curves of the lower edge take.
 */
@Composable
fun rememberCoverCut(
    button: PlayCorner,
    end: Dp?,
    top: Dp = 0.dp,
    gap: Dp = 8.dp,
    foot: Dp = 32.dp,
): Shape = remember(button, end, top, gap, foot) { CoverCut(button, end, top, gap, foot) }

private class CoverCut(
    private val button: PlayCorner,
    private val end: Dp?,
    private val top: Dp,
    private val gap: Dp,
    private val foot: Dp,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        with(density) {
            val side = button.size.container.toPx()
            Outline.Generic(
                cut(
                        size,
                        middle =
                            if (end == null) size.width / 2 else size.width - end.toPx() - side / 2,
                        half = side / 2 + gap.toPx(),
                        radius = button.radius(side) + gap.toPx(),
                        corner = foot.toPx(),
                        flow = foot.toPx() * 0.75f,
                        upper = top.toPx(),
                        both = end == null,
                    )
                    .apply {
                        // The button changes sides with the language of the phone.
                        if (layoutDirection == LayoutDirection.Rtl)
                            transform(
                                Matrix().apply {
                                    translate(x = size.width)
                                    scale(x = -1f)
                                },
                            )
                    },
            )
        }
}

/**
 * [middle], [half] and [radius] are the button with its gap. [corner] rounds the cover, [flow] is
 * the curve that leads from the button back to the lower edge, on [both] sides of a button in the
 * middle.
 */
internal fun cut(
    size: Size,
    middle: Float,
    half: Float,
    radius: Float,
    corner: Float,
    flow: Float,
    upper: Float = 0f,
    both: Boolean = false,
    /** From the lower edge. */
    way: List<Offset> = notch(middle, half, radius, flow),
): Path {
    val right = Offset(1f, 0f)
    val down = Offset(0f, 1f)
    val top = size.height - half
    val room = size.minDimension / 2
    val corner = minOf(corner, room)
    val upper = minOf(upper, room)
    val edge = if (both) way.filter { it.x <= middle } else way
    if (edge.isEmpty() || top < corner)
        // No room to go around the button: a plain cover, under it.
        return Path().apply { smoothRectangle(size.toRect(), upper, upper, corner, corner) }
    // On a low cover, the two corners above the button share what there is.
    val share = top / 2
    val low = minOf(corner, share)
    return Path().apply {
        moveTo(size.width / 2, 0f)
        smoothCorner(Offset(size.width, 0f), right, down, minOf(upper, share), minOf(room, share))
        if (both) {
            smoothCorner(
                Offset(size.width, size.height),
                down,
                -right,
                corner,
                minOf(corner * 2, room),
            )
            for (point in edge.asReversed()) lineTo(middle * 2 - point.x, size.height + point.y)
        } else smoothCorner(Offset(size.width, top), down, -right, low, minOf(corner * 2, share))
        for (point in edge) lineTo(point.x, size.height + point.y)
        smoothCorner(Offset(0f, size.height), -right, -down, corner, room)
        smoothCorner(Offset.Zero, -down, right, upper, room)
        close()
    }
}

/**
 * From above the button to the lower edge: arcs that touch each other, then each point replaced by
 * the average of its neighbours. The straight parts do not move, and the curvature no longer jumps
 * where two arcs meet. Its height is counted from the lower edge.
 */
internal fun notch(
    middle: Float,
    half: Float,
    radius: Float,
    flow: Float,
): List<Offset> {
    // Nothing to go around, or no room to do it: these would never end.
    if (half <= 0f || radius < 0f || flow < 1f) return emptyList()
    val around = Offset(middle - half + radius, radius - half)
    val back = turnBack(around, radius, flow, bottom = 0f)
    val lean = asin(((around.y - back.y) / (radius + flow)).coerceIn(0f, 1f))
    // Half of the neighbours, on each side. Shorter than the straight parts at both ends.
    val near = flow * 0.4f
    val step = near / NEIGHBOURS
    val points = buildList {
        fun line(from: Offset, to: Offset) {
            val length = (to - from).getDistance()
            var d = step / 2
            while (d < length) {
                add(from + (to - from) * (d / length))
                d += step
            }
        }
        fun arc(center: Offset, r: Float, from: Float, to: Float) {
            val length = abs(to - from) * r
            var d = step / 2
            while (d < length) {
                val angle = from + (to - from) * (d / length)
                add(center + Offset(cos(angle), sin(angle)) * r)
                d += step
            }
        }
        val pi = PI.toFloat()
        val start = Offset(around.x, around.y - radius)
        line(start + Offset(near * 2, 0f), start)
        arc(around, radius, pi * 1.5f, pi + lean)
        if (back.y > around.y)
            line(Offset(around.x - radius, around.y), Offset(around.x - radius, back.y))
        arc(back, flow, lean, pi / 2)
        val end = Offset(back.x, 0f)
        line(end, end - Offset(near * 2, 0f))
    }
    return List((points.size - NEIGHBOURS * 2).coerceAtLeast(0)) { i ->
        var sum = Offset.Zero
        for (k in 0..NEIGHBOURS * 2) sum += points[i + k]
        sum / (NEIGHBOURS * 2 + 1f)
    }
}

private const val NEIGHBOURS = 8

/**
 * The middle of the curve that touches the [bottom] edge and, above the middle of the arc [around]
 * the button, that arc; below, the straight side.
 */
internal fun turnBack(around: Offset, radius: Float, flow: Float, bottom: Float): Offset {
    val far = radius + flow
    val down = (bottom - flow - around.y).coerceAtMost(0f)
    return Offset(around.x - sqrt((far * far - down * down).coerceAtLeast(0f)), bottom - flow)
}
