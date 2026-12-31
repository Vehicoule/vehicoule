package org.vehicoule.app.demo

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import org.vehicoule.api.Cover
import org.vehicoule.app.catalog.picture
import org.vehicoule.design.Cover as Picture

/** Those of the demo are files of the app. The real ones are read by Coil from block 3 on. */
@Composable
internal fun DemoCover(cover: Cover?, shape: Shape, modifier: Modifier) =
    Picture(cover?.let { picture(it.large) }, shape, modifier)
