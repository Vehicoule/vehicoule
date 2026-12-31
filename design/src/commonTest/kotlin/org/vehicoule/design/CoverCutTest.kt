package org.vehicoule.design

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.test.Test
import kotlin.test.assertTrue

/** A button of 96 with a gap of 8, whose middle is on the edge, from soft square to round. */
class CoverCutTest {
    private val radii = generateSequence(24f) { it + 0.5f }.takeWhile { it <= 56 }

    @Test
    fun `the curve starts on the button side and ends on the edge`() {
        for (radius in radii) {
            val curve = notch(middle = 300f, half = 56f, radius, flow = 24f, bottom = 200f)
            assertTrue(abs(curve.first().y - 144) < 0.01f, "starts at ${curve.first()}")
            assertTrue(abs(curve.last().y - 200) < 0.01f, "ends at ${curve.last()}")
        }
    }

    @Test
    fun `its curvature never jumps`() {
        for (radius in radii) {
            val curve = notch(middle = 300f, half = 56f, radius, flow = 24f, bottom = 200f)
            val bends =
                curve.windowed(3) { (a, b, c) -> turn(b - a, c - b) / (c - b).getDistance() }
            val jump = bends.zipWithNext { a, b -> abs(b - a) }.max()
            // From an arc of 24 to one of 56 the other way, plain arcs jump by 0.06.
            assertTrue(jump < 0.02f, "$jump for a corner of $radius")
        }
    }

    private fun turn(a: Offset, b: Offset): Float {
        val angle = atan2(b.y, b.x) - atan2(a.y, a.x)
        val whole = 2 * PI.toFloat()
        return (angle + whole * 1.5f) % whole - whole / 2
    }
}
