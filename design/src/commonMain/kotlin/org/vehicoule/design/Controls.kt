package org.vehicoule.design

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonShapes
import androidx.compose.material3.ChipShapes
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemShapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp

/**
 * One family for everything that is tapped: ends a little squarer than half a circle, with
 * continuous corners, as on the boards. The official sizes, and the official change of shape under
 * the finger, are untouched. Only play is round, at rest: that is how it is found at a glance.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object Controls {
    // 38 % of the height, not 50: the continuous corner then has room to start earlier.
    internal val end = CornerSize(38)
    val shape = SmoothCornerShape(end, end, end, end)

    /** Of the official height, whose pressed corner depends on it. */
    @Composable
    fun button(height: Dp = ButtonDefaults.MinHeight) =
        ButtonShapes(shape, ButtonDefaults.shapesFor(height).pressedShape)

    val icon
        @Composable get() = IconButtonShapes(shape, IconButtonDefaults.shapes().pressedShape)

    /** On, it is a soft square: the shape says it as well as the colour. */
    val toggle
        @Composable
        get() =
            with(IconButtonDefaults.toggleableShapes()) {
                IconToggleButtonShapes(this@Controls.shape, pressedShape, checkedShape)
            }

    val chip
        @Composable
        get() = ChipShapes(MaterialTheme.shapes.medium, shape, MaterialTheme.shapes.small)

    /** The official ones are circular, whatever the theme says. */
    @Composable
    fun menuItem(index: Int, count: Int) =
        with(MenuDefaults.itemShape(index, count)) {
            MenuItemShapes((shape as CornerBasedShape).smooth(), selectedShape)
        }

    /** A line of the sidebar. */
    val line
        @Composable
        get() =
            ListItemShapes(
                shape = shape,
                selectedShape = shape,
                pressedShape = MaterialTheme.shapes.medium,
                focusedShape = shape,
                hoveredShape = shape,
                draggedShape = shape,
            )
}
