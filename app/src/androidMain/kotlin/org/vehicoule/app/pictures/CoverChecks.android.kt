package org.vehicoule.app.pictures

import android.content.Context
import org.vehicoule.api.Engine

/** One for the whole app. */
fun picturesOf(engine: Engine, context: Context) =
    Pictures(context, engine.library::cover, engine.online.connected)

fun coverChecks(context: Context): Map<String, suspend () -> String> =
    mapOf("Cover" to { checkCover(context) })
