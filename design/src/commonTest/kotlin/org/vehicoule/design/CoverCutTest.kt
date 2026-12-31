package org.vehicoule.design

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class CoverCutTest {
    /** A button of 96 with a gap of 8, whose middle is on the edge, from soft square to round. */
    @Test
    fun `the curve touches the edge and the button at every step`() {
        val bottom = 200f
        val top = bottom - 56
        var radius = 24f
        while (radius <= 56) {
            val around = Offset(300f, top + radius)
            val back = turnBack(around, radius, flow = 24f, bottom)
            close(bottom - 24, back.y)
            if (back.y <= around.y) close(radius + 24, (around - back).getDistance())
            else close(radius + 24, around.x - back.x)
            radius += 0.5f
        }
    }

    private fun close(expected: Float, found: Float) =
        assertTrue(abs(expected - found) < 0.01f, "$found instead of $expected")
}
