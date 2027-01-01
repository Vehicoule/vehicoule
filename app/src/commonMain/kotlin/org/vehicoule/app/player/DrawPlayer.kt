package org.vehicoule.app.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection.Ltr
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import org.vehicoule.api.Entry
import org.vehicoule.app.catalog.picture
import org.vehicoule.design.PlayCorner
import org.vehicoule.design.box
import org.vehicoule.design.growingCover

/**
 * What moves from the small player to the large one and is not a component: the shade over the
 * page, the ground, and the cover. One drawing, with one cut.
 */
@Composable
internal fun Modifier.drawPlayer(
    growth: Growth,
    swipe: Swipe,
    places: Places,
    corner: PlayCorner,
): Modifier {
    val image = image(swipe.near.current)
    val before = image(swipe.near.before)
    val after = image(swipe.near.after)
    val colors = MaterialTheme.colorScheme
    val small = smallGround()
    return drawWithCache {
        val ground = Path()
        val cover = Path()
        val shade =
            Brush.verticalGradient(
                0.35f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.75f),
                startY = 0f,
                endY = places.cover.height,
            )
        val none = colors.surfaceContainerHighest
        val (barCorner, coverCorner, large) = listOf(24.dp, 16.dp, 32.dp).map { it.toPx() }
        onDrawBehind {
            val part = growth.part
            drawRect(Color.Black, alpha = 0.6f * part)
            val sheet = places.sheet(growth)
            // It goes on under the screen: no corner at its bottom once it is large.
            val below = Rect(sheet.left, sheet.top, sheet.right, sheet.bottom + large * part)
            ground.box(below, lerp(barCorner, large, part))
            drawPath(ground, lerp(small, colors.surface, part))
            leave(growth.words, growth.wordsAt + sheet.topLeft - growth.bar.topLeft, part)
            val box = places.cover(growth)
            cover.growingCover(
                box,
                lerp(coverCorner, large, part),
                corner,
                end = Edge.toPx(),
                part = ((part - 0.5f) / 0.5f).coerceIn(0f, 1f),
                this,
                layoutDirection,
            )
            clipPath(cover) {
                // The covers are side by side, a little apart.
                val step = (box.width + 8.dp.toPx()) * if (layoutDirection == Ltr) 1f else -1f
                val by = swipe.by
                fill(image, box.translate(-by * step, 0f), none)
                if (by > 0f) fill(after, box.translate((1f - by) * step, 0f), none)
                if (by < 0f) fill(before, box.translate((-1f - by) * step, 0f), none)
                translate(box.left, box.bottom - places.cover.height) {
                    drawRect(shade, Offset.Zero, Size(box.width, places.cover.height), part)
                }
            }
            val play = lerp(growth.play.center, places.play, part)
            val ring = growth.ring.size
            leave(growth.ring, play - Offset(ring.width / 2f, ring.height / 2f), part)
        }
    }
}

/** Gone before the cover has grown over it. */
private fun DrawScope.leave(layer: GraphicsLayer, at: Offset, part: Float) {
    val alpha = 1f - part * 7
    if (alpha <= 0f) return
    layer.alpha = alpha
    translate(at.x, at.y) { drawLayer(layer) }
}

@Composable private fun image(entry: Entry?) = entry?.item?.cover?.let { picture(it.large) }

/** The middle of the picture, in the proportions of its place. */
private fun DrawScope.fill(image: ImageBitmap?, box: Rect, none: Color) {
    if (image == null) return drawRect(none, box.topLeft, box.size)
    val scale = maxOf(box.width / image.width, box.height / image.height)
    val seen = IntSize((box.width / scale).toInt(), (box.height / scale).toInt())
    drawImage(
        image,
        IntOffset((image.width - seen.width) / 2, (image.height - seen.height) / 2),
        seen,
        IntOffset(box.left.toInt(), box.top.toInt()),
        IntSize(box.width.toInt() + 1, box.height.toInt() + 1),
    )
}
