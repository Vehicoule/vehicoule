package org.vehicoule.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButtonShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.vehicoule.design.res.Res
import org.vehicoule.design.res.pause
import org.vehicoule.design.res.play

/**
 * Medium, the official one, in the mini player, and large on the edge of an image. The official
 * large one, 96 dp, is heavier than all that is around it: this is the size of the boards. The
 * [icon] is half the button, as on them.
 */
enum class PlaySize(val container: Dp, internal val icon: Dp) {
    MEDIUM(56.dp, 28.dp),
    LARGE(72.dp, 36.dp),
}

/**
 * Follows the corner of a play button, for what goes around it: its progress and the cut of the
 * cover. The button changes its shape by itself and keeps it to itself, so this is the same
 * movement between the same shapes, started by the same events.
 */
@Stable
class PlayCorner
internal constructor(
    internal val size: PlaySize,
    internal val shapes: IconToggleButtonShapes,
    internal val interactions: MutableInteractionSource,
    /** As a part of half the button: 1 is round. */
    private val part: Animatable<Float, AnimationVector1D>,
) {
    internal fun radius(button: Float) = button / 2 * part.value.coerceIn(0f, 1f)
}

/** Round at rest, soft square while playing, squarer under the finger. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberPlayCorner(playing: Boolean, size: PlaySize): PlayCorner {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val shapes =
        when (size) {
            PlaySize.MEDIUM ->
                IconToggleButtonShapes(
                    IconButtonDefaults.mediumRoundShape,
                    IconButtonDefaults.mediumPressedShape,
                    IconButtonDefaults.mediumSelectedRoundShape,
                )
            PlaySize.LARGE ->
                IconToggleButtonShapes(
                    CircleShape,
                    RoundedCornerShape(16.dp).smooth(),
                    RoundedCornerShape(22.dp).smooth(),
                )
        }
    val target =
        part(
            if (pressed) shapes.pressedShape
            else if (playing) shapes.checkedShape else shapes.shape,
            size.container,
        )
    val part = remember { Animatable(target) }
    val movement = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(target) { part.animateTo(target, movement) }
    return remember(size) { PlayCorner(size, shapes, interactions, part) }
}

@Composable
private fun part(shape: Shape, side: Dp): Float =
    with(LocalDensity.current) {
        val px = side.toPx()
        (shape as CornerBasedShape).topStart.toPx(Size(px, px), this) / (px / 2)
    }

/** The official toggle button. [label] is what it turns on: "Play", said as on or off. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayButton(
    playing: Boolean,
    onChange: (Boolean) -> Unit,
    label: String,
    corner: PlayCorner,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) =
    FilledIconToggleButton(
        playing,
        onChange,
        corner.shapes,
        modifier.size(corner.size.container),
        enabled = enabled,
        // Ink in both states: the shape and the icon say which one it is.
        colors =
            IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                checkedContainerColor = MaterialTheme.colorScheme.primary,
                checkedContentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        interactionSource = corner.interactions,
    ) {
        Icon(
            painterResource(if (playing) Res.drawable.pause else Res.drawable.play),
            label,
            Modifier.size(corner.size.icon),
        )
    }
