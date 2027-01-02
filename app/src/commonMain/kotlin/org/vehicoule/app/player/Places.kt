package org.vehicoule.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlin.math.pow

/**
 * Where the parts of the large player are, in the whole window: [sheet], [cover] and the middle of
 * [play] when nothing has scrolled. As its list scrolls, the sheet goes up to the top, then the
 * cover gets shorter, down to [strip]. With the lyrics, as [read] goes from 0 to 1, it grows
 * instead: from the top of the screen down to [deep]. Read when drawing, it only draws again what
 * has moved.
 */
@Stable
internal class Places(
    val sheet: Rect,
    val cover: Rect,
    val play: Offset,
    strip: Float,
    private val fold: Fold,
    private val lyrics: State<Float>,
    /** Where the cover ends with the lyrics on it. */
    private val deep: () -> Float,
) {
    /** A cover that is not higher than that goes up without getting shorter. */
    private val strip = strip.coerceAtMost(cover.bottom - sheet.top.coerceAtLeast(0f))

    val read
        get() = lyrics.value

    val top by derivedStateOf {
        val highest = sheet.top.coerceAtMost(0f)
        lerp((sheet.top - fold.by).coerceAtLeast(highest), highest, read)
    }

    /**
     * Where the cover would end without lyrics: what the list has under it has scrolled to there.
     */
    val under by derivedStateOf {
        (cover.bottom - fold.by).coerceAtLeast(strip)
    }

    /** Of the cover. The middle of the play button is always there. */
    val bottom by derivedStateOf {
        if (read == 0f) under else lerp(under, deep().coerceAtLeast(strip), read)
    }

    /** From 0, the whole cover, to 1, when only the strip is left. */
    val folded by derivedStateOf {
        val way = cover.bottom - strip
        // Once the sheet is at the top, or before if the cover has little to lose.
        val start = sheet.top.coerceIn(0f, way.coerceAtLeast(0f) / 2)
        val part = (fold.by - start) / (way - start).coerceAtLeast(1f)
        part.coerceIn(0f, 1f) * (1f - read)
    }

    /** Its top follows the finger. It is large a little before, so that what is on it fits. */
    fun cover(growth: Growth): Rect {
        val now = Rect(cover.left, top, cover.right, bottom)
        val grown = lerp(growth.cover, now, early(growth.part, 2))
        return grown.translate(0f, lerp(growth.cover.top, now.top, growth.part) - grown.top)
    }

    /** As wide as the screen almost at once: nothing that moves with it sticks out. */
    fun sheet(growth: Growth): Rect {
        val grown = lerp(growth.bar, sheet, early(growth.part, 4))
        return Rect(
            grown.left,
            lerp(growth.bar.top, top, growth.part),
            grown.right,
            grown.bottom,
        )
    }

    fun play(growth: Growth) = lerp(growth.play.center, Offset(play.x, bottom), growth.part)

    private fun early(part: Float, by: Int) = 1f - (1f - part).pow(by)
}

@Composable
internal fun rememberPlaces(
    window: Dp,
    height: Dp,
    width: Dp,
    top: Dp,
    image: Dp,
    strip: Dp,
    fold: Fold,
    lyrics: State<Float>,
    deep: () -> Float,
): Places {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return remember(
        window,
        height,
        width,
        top,
        image,
        strip,
        fold,
        lyrics,
        deep,
        density,
        direction,
    ) {
        with(density) {
            val start = ((window - width) / 2).toPx()
            val end = start + width.toPx()
            val away = (Edge + Play / 2).toPx()
            val bottom = (top + image).toPx()
            Places(
                Rect(start, top.toPx(), end, height.toPx()),
                Rect(start, top.toPx(), end, bottom),
                Offset(
                    if (direction == LayoutDirection.Ltr) end - away else start + away,
                    bottom,
                ),
                strip.toPx(),
                fold,
                lyrics,
                deep,
            )
        }
    }
}
