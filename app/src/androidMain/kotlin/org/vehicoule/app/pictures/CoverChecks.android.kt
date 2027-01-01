package org.vehicoule.app.pictures

import android.content.Context

fun coverChecks(context: Context): Map<String, suspend () -> String> =
    mapOf("Cover" to { checkCover(context) })
