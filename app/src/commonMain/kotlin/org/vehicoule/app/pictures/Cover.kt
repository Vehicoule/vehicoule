package org.vehicoule.app.pictures

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.vehicoule.api.Cover
import org.vehicoule.design.seen

/**
 * A cover that fills its place. Its corners are cut once, in the picture: nothing is cut again on
 * each frame. A plain grey holds its place until it is read, and when there is none, with [none] on
 * it.
 */
@Composable
internal fun Cover(
    cover: Cover?,
    shape: Shape,
    modifier: Modifier,
    none: DrawableResource? = null,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val finish = remember(shape, density, direction) { Finish.Cut(shape, density, direction) }
    val shown = rememberShown(cover, finish)
    val ground = MaterialTheme.colorScheme.surfaceContainerHighest
    val icon = none?.takeIf { cover == null }?.let { painterResource(it) }
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(
        modifier.onSizeChanged(shown::fits).drawWithCache {
            val outline =
                lazy(LazyThreadSafetyMode.NONE) {
                    shape.createOutline(size, layoutDirection, this)
                }
            val place = IntSize(size.width.toInt(), size.height.toInt())
            onDrawBehind {
                val image = shown.image
                // Its own size but for the moment when its place has just changed.
                if (image != null) drawImage(image, dstSize = place)
                else {
                    drawOutline(outline.value, ground)
                    if (icon != null)
                        inset(size.width / 4, size.height / 4) {
                            with(icon) { draw(size, colorFilter = ColorFilter.tint(ink)) }
                        }
                }
            }
        },
    )
}

/** The same one, blurred once into a small picture, behind words. */
@Composable
internal fun BlurredCover(cover: Cover?, modifier: Modifier) {
    val shown = rememberShown(cover, Finish.Blurred, Blur)
    Spacer(
        modifier.drawBehind {
            val image = shown.image ?: return@drawBehind
            val scale = maxOf(size.width / image.width, size.height / image.height)
            val seen = seen(size, scale)
            drawImage(
                image,
                IntOffset((image.width - seen.width) / 2, (image.height - seen.height) / 2),
                seen,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                filterQuality = FilterQuality.Low,
            )
        },
    )
}

/** Nothing of the details is left of it. */
private val Blur = IntSize(64, 64)

/**
 * For who draws it by hand, in a place of this [size]. Asked while drawing, it composes nothing.
 */
@Composable
internal fun rememberWholeCover(cover: Cover?, size: IntSize): () -> ImageBitmap? {
    val shown = rememberShown(cover, Finish.Whole, size)
    LaunchedEffect(shown, size) { shown.fits(size) }
    return remember(shown) { { shown.image } }
}

/** The same, [Finish.Blurred]. */
@Composable
internal fun rememberBlurredCover(cover: Cover?): () -> ImageBitmap? {
    val shown = rememberShown(cover, Finish.Blurred, Blur)
    return remember(shown) { { shown.image } }
}

@Composable
private fun rememberShown(cover: Cover?, finish: Finish, size: IntSize = IntSize.Zero): Shown {
    val pictures = LocalPictures.current
    // Another cover in the same place has the same size.
    val place = remember { mutableStateOf(size) }
    val shown = remember(pictures, cover, finish) { Shown(pictures, cover, finish, place) }
    if (cover != null) LaunchedEffect(shown) { shown.read() }
    return shown
}

private const val RESIZED = 100L

/** One cover in one place. Never the picture of another one, even while it is read. */
@Stable
private class Shown(
    private val pictures: Pictures,
    private val cover: Cover?,
    private val finish: Finish,
    place: MutableState<IntSize>,
) {
    private var place by place
    private var of: Picture? = null

    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    init {
        Snapshot.withoutReadObservation { look() }
    }

    /** Before the first drawing: what is in memory is there at once. */
    fun fits(size: IntSize) {
        if (size == place) return
        place = size
        look()
    }

    private fun picture() =
        cover?.takeIf { place.width > 0 && place.height > 0 }?.let { Picture(it, place, finish) }

    private fun look() {
        val picture = picture() ?: return
        show(picture, pictures.kept(picture) ?: return)
    }

    private fun show(picture: Picture, image: ImageBitmap) {
        of = picture
        this.image = image
    }

    suspend fun read() =
        snapshotFlow(::picture).collectLatest { picture ->
            if (picture == null) return@collectLatest
            // While a window is made larger, the one that is there is enough.
            if (image != null && of != picture) delay(RESIZED)
            var soon = true
            while (of != picture) {
                val image = pictures.read(picture)
                if (image != null) show(picture, image)
                // A file of the device does not get better.
                else if (!Address(picture.address).online) return@collectLatest
                else soon = pictures.again(soon)
            }
        }
}

/** Over a small image with words at its bottom. */
internal val TileShade =
    Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.15f),
        0.55f to Color.Black.copy(alpha = 0.55f),
        1f to Color.Black.copy(alpha = 0.8f),
    )
