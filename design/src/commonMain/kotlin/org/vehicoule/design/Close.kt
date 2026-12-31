package org.vehicoule.design

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The content type of an item laid on the page without a ground of its own: words, mostly. */
data object Bare

/**
 * What leaves a list closes with its own curve, as on the boards, instead of being cut in a
 * straight line: its corners become ellipses and it narrows. A [Bare] item has no corners: its last
 * line fades.
 *
 * The curve is drawn over the one or two items on the edge, in the colour of the plain [ground].
 * The rows do not know about it, and nothing is cut nor put in a layer. [side] is the margin of the
 * items, [top] and [bottom] the space left free inside the list, [corner] the corner of an item.
 */
fun Modifier.closing(
    list: LazyListState,
    ground: Color,
    side: Dp,
    top: Dp = 0.dp,
    bottom: Dp = 0.dp,
    corner: Dp = 4.dp,
) = drawWithCache {
    val path = Path().apply { fillType = PathFillType.EvenOdd }
    val first = top.toPx()
    val last = size.height - bottom.toPx()
    val left = side.toPx()
    val width = size.width - left * 2
    onDrawWithContent {
        drawContent()
        val layout = list.layoutInfo
        val items = layout.visibleItemsInfo
        for (i in items.indices) {
            val item = items[i]
            val start = (item.offset - layout.viewportStartOffset).toFloat()
            val end = start + item.size
            val above = start < first
            if (!above && end <= last) continue
            val seen = Rect(left, maxOf(start, first), left + width, minOf(end, last))
            if (seen.height <= 0f) continue
            if (item.isBare) {
                // The ground comes over the words: from nothing, 18 dp inside, to full at the edge.
                val far =
                    minOf(18.dp.toPx(), if (above) first - start + 8.dp.toPx() else end - last)
                val edge = if (above) seen.top else seen.bottom
                val inside = if (above) edge + far else edge - far
                drawRect(
                    Brush.verticalGradient(listOf(ground, ground.copy(alpha = 0f)), edge, inside),
                    Offset(left, minOf(edge, inside)),
                    Size(width, far),
                )
                continue
            }
            val open = ease(seen.height / minOf(item.size.toFloat(), 76.dp.toPx()))
            // A row of a computer is very wide: its ellipse stays the one of a phone.
            val wide = minOf(width, 400.dp.toPx())
            val round = corner.toPx()
            val curve =
                CornerRadius(
                    round + (1 - open) * wide * 0.2f,
                    minOf(seen.height * 0.6f, round + (1 - open) * 10.dp.toPx()),
                )
            val kept = CornerRadius(round)
            val narrower = (1 - open) * wide * 0.05f
            path.rewind()
            path.fillType = PathFillType.EvenOdd
            path.addRect(seen.inflate(1f))
            path.addRoundRect(
                RoundRect(
                    seen.left + narrower,
                    seen.top,
                    seen.right - narrower,
                    seen.bottom,
                    if (above) curve else kept,
                    if (above) curve else kept,
                    if (above) kept else curve,
                    if (above) kept else curve,
                ),
            )
            drawPath(path, ground)
            val gone = 1 - ease(seen.height / 26.dp.toPx())
            if (gone > 0f) drawRect(ground, seen.topLeft, seen.size, gone)
        }
        if (first > 0f) drawRect(ground, size = Size(size.width, first))
        if (last < size.height)
            drawRect(ground, Offset(0f, last), Size(size.width, size.height - last))
    }
}

private val LazyListItemInfo.isBare
    get() = contentType == Bare

private fun ease(part: Float) = part.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
