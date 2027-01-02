package org.vehicoule.app.pictures

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.PlatformContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.vehicoule.api.Answer
import org.vehicoule.app.res.Res

/** In the released app, where unused code is removed, and on the Mac, where it is native. */
internal suspend fun checkCover(context: PlatformContext): String {
    val bytes = Res.readBytes("files/covers/berry.jpg")
    var why: Throwable? = null
    val pictures =
        Pictures(context, { Answer.Ok(bytes) }, MutableStateFlow(true), failed = { why = it })
    val round = Finish.Cut(CircleShape, Density(1f), LayoutDirection.Ltr)
    val picture = Picture("cover:check", IntSize(96, 96), round)
    val seen = checkNotNull(pictures.read(picture)) { "not read: $why" }.toPixelMap()
    check(seen.width == 96 && seen.height == 96) { "${seen.width} x ${seen.height}" }
    check(seen[0, 0].alpha == 0f && seen[48, 48].alpha == 1f) { "not cut" }
    checkNotNull(pictures.kept(picture)) { "not kept" }
    return "read, cut and kept"
}
