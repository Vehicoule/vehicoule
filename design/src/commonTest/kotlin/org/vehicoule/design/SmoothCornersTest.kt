package org.vehicoule.design

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Interpolatable
import androidx.compose.ui.unit.Density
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
}
