package org.vehicoule.design

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * The official sizes with continuous (G2) corners. Given to the theme, every official component
 * takes them by itself. The two smallest stay circular: nobody sees the difference at 4 and 8 dp,
 * and a circular corner costs less to draw.
 */
internal val SmoothShapes =
    with(Shapes()) {
        copy(
            medium = medium.smooth(),
            large = large.smooth(),
            largeIncreased = largeIncreased.smooth(),
            extraLarge = extraLarge.smooth(),
            extraLargeIncreased = extraLargeIncreased.smooth(),
            extraExtraLarge = extraExtraLarge.smooth(),
        )
    }

internal fun CornerBasedShape.smooth() = SmoothCornerShape(topStart, topEnd, bottomEnd, bottomStart)

/** A rectangle whose corners leave the sides without a jump of curvature. */
class SmoothCornerShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {
    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        if (topStart + topEnd + bottomEnd + bottomStart == 0f)
            return Outline.Rectangle(size.toRect())
        val ltr = layoutDirection == LayoutDirection.Ltr
        return Outline.Generic(
            Path().apply {
                smoothRectangle(
                    size.toRect(),
                    if (ltr) topStart else topEnd,
                    if (ltr) topEnd else topStart,
                    if (ltr) bottomEnd else bottomStart,
                    if (ltr) bottomStart else bottomEnd,
                )
            },
        )
    }

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ) = SmoothCornerShape(topStart, topEnd, bottomEnd, bottomStart)

    /** The official components ask for it when they change shape, from or to a circle too. */
    override fun lerp(other: Any?, t: Float): Any? {
        val end = other as? CornerBasedShape ?: return null
        if (end !is SmoothCornerShape && end !is RoundedCornerShape) return null
        if (t == 0f) return this
        if (t == 1f) return end
        return SmoothCornerShape(
            between(topStart, end.topStart, t),
            between(topEnd, end.topEnd, t),
            between(bottomEnd, end.bottomEnd, t),
            between(bottomStart, end.bottomStart, t),
        )
    }

    override fun equals(other: Any?) =
        other is SmoothCornerShape &&
            topStart == other.topStart &&
            topEnd == other.topEnd &&
            bottomEnd == other.bottomEnd &&
            bottomStart == other.bottomStart

    override fun hashCode() = listOf(topStart, topEnd, bottomEnd, bottomStart).hashCode()

    /** What is cut with it is kept under this name. */
    override fun toString() = "SmoothCornerShape($topStart, $topEnd, $bottomEnd, $bottomStart)"
}

private fun between(a: CornerSize, b: CornerSize, t: Float) =
    object : CornerSize {
        override fun toPx(shapeSize: Size, density: Density): Float {
            val from = a.toPx(shapeSize, density)
            // The official spring goes past its end: a corner under zero would close the app.
            return (from + (b.toPx(shapeSize, density) - from) * t).coerceAtLeast(0f)
        }
    }

/** Of every white surface, on a phone and in a window. */
private val Sheet = CornerSize(32.dp)

/** Upper corners only: the sheet a page is laid on. */
val SheetShape = SmoothCornerShape(Sheet, Sheet, CornerSize(0.dp), CornerSize(0.dp))

/** A sheet with grey all around it, in a window. */
val PaneShape = SmoothCornerShape(Sheet, Sheet, Sheet, Sheet)

/**
 * Starts in the middle of the top side and goes clockwise, so that a progress can follow it. A
 * corner takes half of the smallest side at most, or two of them would cross.
 */
internal fun Path.smoothRectangle(
    box: Rect,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
) {
    val half = box.minDimension / 2
    val right = Offset(1f, 0f)
    val down = Offset(0f, 1f)
    moveTo(box.center.x, box.top)
    smoothCorner(box.topRight, right, down, topRight.coerceAtMost(half), half)
    smoothCorner(box.bottomRight, down, -right, bottomRight.coerceAtMost(half), half)
    smoothCorner(box.bottomLeft, -right, -down, bottomLeft.coerceAtMost(half), half)
    smoothCorner(box.topLeft, -down, right, topLeft.coerceAtMost(half), half)
    close()
}

/**
 * A corner that arrives [along] a side and leaves [away] from it. It is as round as a circle of
 * [radius] in its middle, but starts earlier: on the side, its curvature is zero. When there is no
 * [room] to start earlier it becomes the circle, so that a round button is exactly round.
 */
internal fun Path.smoothCorner(
    corner: Offset,
    along: Offset,
    away: Offset,
    radius: Float,
    room: Float,
) {
    if (radius <= 0f) return lineTo(corner.x, corner.y)
    val start = (radius * EARLIER).coerceAtMost(room).coerceAtLeast(radius)
    val smooth = (start / radius - 1) / (EARLIER - 1)
    val middle = radius * MIDDLE
    fun mix(circle: Float, continuous: Float) = circle + (continuous - circle) * smooth
    fun at(a: Float, b: Float) = corner - along * a + away * b
    // Both handles lie on the side when the corner is continuous: that is what makes it so.
    val first = mix(start - radius * 0.2652f, (start + middle * 2) / 2)
    val second = mix(middle + radius * 0.1875f, middle * 2)
    val lift = mix(middle - radius * 0.1875f, 0f)
    val from = at(start, 0f)
    lineTo(from.x, from.y)
    curve(at(first, 0f), at(second, lift), at(middle, middle))
    curve(at(lift, second), at(0f, first), at(0f, start))
}

private fun Path.curve(a: Offset, b: Offset, end: Offset) =
    cubicTo(a.x, a.y, b.x, b.y, end.x, end.y)

/** Where a continuous corner starts, for the look of a circular one: the boards' curve. */
private const val EARLIER = 1.307f

/** How far from both sides the middle of a circular corner is: 1 - 1/√2. */
private const val MIDDLE = 0.2929f
