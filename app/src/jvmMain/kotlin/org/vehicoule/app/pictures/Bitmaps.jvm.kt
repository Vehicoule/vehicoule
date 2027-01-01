package org.vehicoule.app.pictures

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import coil3.Bitmap
import coil3.ImageLoader
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data

internal actual fun ImageLoader.Builder.emptiedInBackground() = this

internal actual fun Bitmap.forCompose(): ImageBitmap = asComposeImageBitmap()

// Or each drawing of it would copy all its pixels. Coil does it for what it decodes.
internal actual fun ImageBitmap.forCoil(): Bitmap = asSkiaBitmap().apply { setImmutable() }

internal actual fun tooLarge(bytes: ByteArray): Boolean =
    Data.makeFromBytes(bytes).use { data ->
        // What is not a picture is refused by the decoder.
        val codec = runCatching { Codec.makeFromData(data) }.getOrNull() ?: return false
        codec.use { it.width.toLong() * it.height > MAX_PIXELS }
    }
