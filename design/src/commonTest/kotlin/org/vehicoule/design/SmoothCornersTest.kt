package org.vehicoule.design

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Interpolatable
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SmoothCornersTest {
    /** Without it, an official component that changes shape would close the app. */
    @Test
    fun `an official circle turns into our corners and back`() {
        val ours = SmoothShapes.large
        for ((from, to) in
            listOf(CircleShape to ours, ours to CircleShape, ours to SmoothShapes.medium)) {
            val between = assertIs<CornerBasedShape>(Interpolatable.lerp(from, to, 0.5f))
            fun px(shape: CornerBasedShape) = shape.topStart.toPx(Size(80f, 80f), Density(1f))
            assertEquals((px(from) + px(to)) / 2, px(between), 0.01f)
        }
    }

    @Test
    fun `a spring that goes too far never asks for a corner under zero`() {
        val square = CornerSize(0f).let { SmoothCornerShape(it, it, it, it) }
        for ((from, to, t) in
            listOf(Triple(SmoothShapes.large, square, 1.1f), Triple(square, CircleShape, -0.1f))) {
            val past = assertIs<CornerBasedShape>(Interpolatable.lerp(from, to, t))
            assertEquals(0f, past.topStart.toPx(Size(80f, 80f), Density(1f)))
        }
    }

    @Test
    fun `it ends on the very shape it goes to`() {
        val round = RoundedCornerShape(8.dp)
        assertEquals<Any?>(round, Interpolatable.lerp(SmoothShapes.large, round, 1f))
    }
}
