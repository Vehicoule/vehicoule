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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection.Ltr
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import org.vehicoule.app.pictures.rememberBlurredCover
import org.vehicoule.app.pictures.rememberWholeCover
import org.vehicoule.design.CoverEdge
import org.vehicoule.design.PlayCorner
import org.vehicoule.design.box
import org.vehicoule.design.growingCover
import org.vehicoule.design.seen

/**
 * What moves from the small player to the large one and is not a component: the shade over the page
 * when it is [over] one, the ground, and the cover. One drawing, with one cut.
 */
@Composable
internal fun Modifier.drawPlayer(
    growth: Growth,
    near: Near,
    swipe: Swipe,
    places: Places,
    corner: PlayCorner,
    over: Boolean,
    /** Its lyrics are on the cover, or about to be. */
    reads: Boolean,
): Modifier {
    val size = places.cover.size.let { IntSize(it.width.roundToInt(), it.height.roundToInt()) }
    val image = rememberWholeCover(near.current.item.cover, size)
    val before = rememberWholeCover(near.before?.item?.cover, size)
    val after = rememberWholeCover(near.after?.item?.cover, size)
    val blurred = if (reads) rememberBlurredCover(near.current.item.cover) else null
    val blurredBefore = if (reads) rememberBlurredCover(near.before?.item?.cover) else null
    val blurredAfter = if (reads) rememberBlurredCover(near.after?.item?.cover) else null
    val colors = MaterialTheme.colorScheme
    val small = smallGround()
    return drawWithCache {
        val ground = Path()
        val cover = Path()
        val edge = CoverEdge()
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
            if (over) drawRect(Color.Black, alpha = 0.6f * part)
            val sheet = places.sheet(growth)
            // It goes on under the screen: no corner at its bottom once it is large.
            val below = Rect(sheet.left, sheet.top, sheet.right, sheet.bottom + large * part)
            ground.box(below, lerp(barCorner, large, part))
            drawPath(ground, lerp(small, colors.surface, part))
            val box = places.cover(growth)
            cover.growingCover(
                box,
                lerp(coverCorner, large, part),
                corner,
                end = Edge.toPx(),
                part = ((part - 0.5f) / 0.5f).coerceIn(0f, 1f),
                edge,
                this,
                layoutDirection,
            )
            // Shorter, it shows the middle of the same picture, which keeps its size.
            val whole =
                box.height * (places.cover.height / (places.bottom - places.top)).coerceAtLeast(1f)
            val full = Rect(box.left, box.center.y - whole / 2, box.right, box.center.y + whole / 2)
            clipPath(cover) {
                // The covers are side by side, a little apart.
                val step = (box.width + 8.dp.toPx()) * if (layoutDirection == Ltr) 1f else -1f
                val by = swipe.by
                val read = places.read
                fun fill(sharp: ImageBitmap?, blurred: ImageBitmap?, at: Float) {
                    val place = full.translate(at * step, 0f)
                    if (read < 1f || blurred == null) fill(sharp, place, none)
                    if (read > 0f && blurred != null) fill(blurred, place, none, read)
                }
                fill(image(), blurred?.invoke(), -by)
                if (by > 0f && near.after != null) fill(after(), blurredAfter?.invoke(), 1f - by)
                if (by < 0f && near.before != null)
                    fill(before(), blurredBefore?.invoke(), -1f - by)
                // The title comes on what was the clear part of the cover, or the lyrics do.
                val dark = maxOf(0.45f * places.folded, LyricsShade * read)
                drawRect(Color.Black, alpha = dark * part)
                translate(box.left, box.bottom - places.cover.height) {
                    drawRect(shade, Offset.Zero, Size(box.width, places.cover.height), part)
                }
            }
        }
    }
}

/** White on a white cover still reads at 5.7 to 1, and at 3.2 the lines that are not sung. */
internal const val LyricsShade = 0.6f

/** The middle of the picture, in the proportions of its place. */
private fun DrawScope.fill(image: ImageBitmap?, box: Rect, none: Color, alpha: Float = 1f) {
    if (box.width < 1f || box.height < 1f) return
    if (image == null) return drawRect(none, box.topLeft, box.size)
    val scale = maxOf(box.width / image.width, box.height / image.height)
    val seen = seen(box.size, scale)
    drawImage(
        image,
        IntOffset((image.width - seen.width) / 2, (image.height - seen.height) / 2),
        seen,
        IntOffset(box.left.toInt(), box.top.toInt()),
        IntSize(box.width.toInt() + 1, box.height.toInt() + 1),
        alpha,
    )
}
