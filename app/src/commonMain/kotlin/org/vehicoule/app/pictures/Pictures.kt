package org.vehicoule.app.pictures

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.Bitmap
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.toBitmap
import coil3.transform.Transformation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.design.blurred
import org.vehicoule.design.cut

/**
 * The covers that the engine can [read], decoded at the size they are shown. The last ones stay in
 * memory as they are drawn, so that a row that comes back costs nothing. Those of the network stay
 * in the cache folder of the system too. It outlives the screens: one that turns reads nothing
 * again.
 */
class Pictures
internal constructor(
    private val context: PlatformContext,
    read: suspend (address: String) -> Answer<ByteArray>,
    private val connected: StateFlow<Boolean>,
    disk: DiskCache? = null,
    /** The screens only need to know that there is none. */
    private val failed: (Throwable) -> Unit = {},
) {
    private val memory = MemoryCache.Builder().maxSizeBytes(MEMORY).build()
    private val loader =
        ImageLoader.Builder(context)
            .components { add(CoverFetcher.Factory(read), Address::class) }
            .memoryCache(memory)
            .apply { if (disk != null) diskCache(disk) }
            .emptiedInBackground()
            .build()

    /** Without waiting: null when it has to be read. */
    internal fun kept(picture: Picture): ImageBitmap? =
        memory[picture.key]?.image?.toBitmap()?.forCompose()

    /**
     * Null when there is none. The rows of an album ask for the same one at once: it is read for
     * the first, and the others wait for it. Only from the thread of the screens.
     */
    internal suspend fun read(picture: Picture): ImageBitmap? {
        val reading = readings.getOrPut(picture) { Reading() }
        reading.waiting++
        try {
            return reading.turn.withLock {
                // When the one before went away in the middle, this one starts again.
                if (!reading.done) {
                    reading.image = kept(picture) ?: load(picture)
                    reading.done = true
                }
                reading.image
            }
        } finally {
            if (--reading.waiting == 0) readings -= picture
        }
    }

    private class Reading {
        val turn = Mutex()
        var waiting = 0
        var done = false
        var image: ImageBitmap? = null
    }

    private val readings = HashMap<Picture, Reading>()

    private suspend fun load(picture: Picture): ImageBitmap? {
        val request =
            ImageRequest.Builder(context)
                .data(Address(picture.address))
                .size(picture.size.width, picture.size.height)
                .scale(Scale.FILL)
                // A small one is enlarged while it is drawn: it would take ten times its memory.
                .precision(Precision.INEXACT)
                // Kept under our own name, or nobody could find it without waiting.
                .memoryCachePolicy(CachePolicy.DISABLED)
        if (picture.finish != Finish.Whole) request.transformations(Finishing(picture))
        val image =
            when (val result = loader.execute(request.build())) {
                is SuccessResult -> result.image
                is ErrorResult -> return null.also { failed(result.throwable) }
            }
        memory[picture.key] = MemoryCache.Value(image)
        return image.toBitmap().forCompose()
    }

    private val Picture.key
        get() = MemoryCache.Key("$this")

    /**
     * Waits for the moment to ask again after a failure. Once soon after when there is a network,
     * which may have just come back and not answer yet, then only when it has gone and come back.
     * Returns whether [soon] is for the next time too.
     */
    internal suspend fun again(soon: Boolean): Boolean {
        if (connected.value) {
            // It may go meanwhile: then its return is what counts.
            val gone =
                withTimeoutOrNull(if (soon) SOON else Long.MAX_VALUE) { connected.first { !it } }
            if (gone == null) return false
        }
        connected.first { it }
        return true
    }
}

internal val LocalPictures = staticCompositionLocalOf<Pictures> { error("Only inside the shell") }

/** Where a cover is, as the engine knows it. */
@JvmInline
internal value class Address(val value: String) {
    /** The others are files of the device. */
    val online
        get() = value.startsWith("https:")
}

/** One cover as it is shown: [size] in pixels is that of its place. Its text is its name. */
internal data class Picture(val address: String, val size: IntSize, val finish: Finish) {
    constructor(
        cover: Cover,
        size: IntSize,
        finish: Finish,
    ) : this(
        cover.small?.takeIf { maxOf(size.width, size.height) <= SMALL } ?: cover.large,
        size,
        finish,
    )
}

/** Some hundreds of rows, or some tens of large covers. */
private const val MEMORY = 64L * 1024 * 1024

private const val SOON = 5_000L

/** The small picture of a cover has at least 200 pixels, most often 300. */
private const val SMALL = 256

/** What is done to a picture once, when it is read. */
internal sealed interface Finish {
    fun of(image: ImageBitmap, size: IntSize): ImageBitmap = image

    /** At least as large as its place on both sides, unless there is no such picture. */
    data object Whole : Finish

    data object Blurred : Finish {
        override fun of(image: ImageBitmap, size: IntSize) = image.blurred()
    }

    /** The middle of it, in the [shape] of its place. */
    data class Cut(val shape: Shape, val density: Density, val direction: LayoutDirection) :
        Finish {
        override fun of(image: ImageBitmap, size: IntSize) =
            image.cut(size, shape, density, direction)
    }
}

private class Finishing(private val picture: Picture) : Transformation() {
    override val cacheKey = "$picture"

    override suspend fun transform(input: Bitmap, size: Size) =
        picture.finish.of(input.forCompose(), picture.size).forCoil()
}

/** Google counts the pictures of an app that is not on screen. */
internal expect fun ImageLoader.Builder.emptiedInBackground(): ImageLoader.Builder

internal expect fun Bitmap.forCompose(): ImageBitmap

internal expect fun ImageBitmap.forCoil(): Bitmap
