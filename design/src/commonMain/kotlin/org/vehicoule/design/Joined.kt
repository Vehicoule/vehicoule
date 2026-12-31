package org.vehicoule.design

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.SplitButtonShapes
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.ui.unit.dp

/** Joined buttons: the same ends as a button alone, and small corners where they meet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object Joined {
    private val end = Controls.end
    private val inner = CornerSize(8.dp)
    private val pressed = CornerSize(4.dp)
    private val whole = Controls.shape
    private val first = SmoothCornerShape(end, inner, inner, end)
    private val last = SmoothCornerShape(inner, end, end, inner)
    private val between = SmoothCornerShape(inner, inner, inner, inner)
    private val top = SmoothCornerShape(end, end, inner, inner)
    private val bottom = SmoothCornerShape(inner, inner, end, end)
    private val firstPressed = SmoothCornerShape(end, pressed, pressed, end)
    private val lastPressed = SmoothCornerShape(pressed, end, end, pressed)
    private val betweenPressed = SmoothCornerShape(pressed, pressed, pressed, pressed)

    /** The official space between them. */
    val space = ButtonGroupDefaults.ConnectedSpaceBetween

    /** The chosen one is whole, as in the official group. */
    fun toggle(index: Int, count: Int) =
        ToggleButtonShapes(rest(index, count), press(index, count), whole)

    fun icon(index: Int, count: Int) = IconButtonShapes(rest(index, count), press(index, count))

    /** One above the other. */
    fun column(index: Int, count: Int) =
        IconToggleButtonShapes(
            if (index == 0) top else if (index == count - 1) bottom else between,
            betweenPressed,
            whole,
        )

    /** The two halves of a split button. */
    val splitStart = SplitButtonShapes(first, firstPressed, null)
    val splitEnd = SplitButtonShapes(last, lastPressed, whole)

    private fun rest(index: Int, count: Int) =
        if (index == 0) first else if (index == count - 1) last else between

    private fun press(index: Int, count: Int) =
        if (index == 0) firstPressed else if (index == count - 1) lastPressed else betweenPressed
}
