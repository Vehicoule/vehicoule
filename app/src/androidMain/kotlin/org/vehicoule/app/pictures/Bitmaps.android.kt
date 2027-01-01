package org.vehicoule.app.pictures

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.Bitmap
import coil3.ImageLoader
import coil3.memoryCacheMaxSizePercentWhileInBackground

internal actual fun ImageLoader.Builder.emptiedInBackground() =
    memoryCacheMaxSizePercentWhileInBackground(0.0)

internal actual fun Bitmap.forCompose(): ImageBitmap = asImageBitmap()

internal actual fun ImageBitmap.forCoil(): Bitmap = asAndroidBitmap()

internal actual fun tooLarge(bytes: ByteArray): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS
}
