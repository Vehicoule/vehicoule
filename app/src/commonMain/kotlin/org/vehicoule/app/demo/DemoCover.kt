package org.vehicoule.app.demo

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vehicoule.api.Cover
import org.vehicoule.app.catalog.picture
import org.vehicoule.design.Cover as Picture
import org.vehicoule.design.blurred

/** Those of the demo are files of the app. The real ones will be read by Coil. */
@Composable
internal fun DemoCover(cover: Cover?, shape: Shape, modifier: Modifier) =
    Picture(cover?.let { picture(it.large) }, shape, modifier)

/** The same one, blurred once, behind words. */
@Composable
internal fun DemoBlur(cover: Cover?, modifier: Modifier) {
    val sharp = cover?.let { picture(it.large) }
    val soft by
        produceState<ImageBitmap?>(null, sharp) {
            value = sharp?.let { withContext(Dispatchers.Default) { it.blurred() } }
        }
    Spacer(
        modifier.drawBehind {
            val image = soft ?: return@drawBehind
            val scale = maxOf(size.width / image.width, size.height / image.height)
            val seen = IntSize((size.width / scale).toInt(), (size.height / scale).toInt())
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
