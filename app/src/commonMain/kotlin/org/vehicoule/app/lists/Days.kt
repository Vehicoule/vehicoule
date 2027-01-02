package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Played
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.today
import org.vehicoule.app.res.yesterday

/** The day of a moment where the user is, as a number that grows by one each day. */
internal expect fun dayOf(ms: Long): Long

/** When it begins for the user. */
internal expect fun startOf(day: Long): Long

/** As people say it, in the language of the app: Saturday, then December 12, 2026. */
internal expect fun nameOf(day: Long, near: Boolean): String

/** 21:04, as the device writes it. */
internal expect fun timeOf(ms: Long): String

private fun today() = dayOf(Clock.System.now().toEpochMilliseconds())

/** When today began. Changes at midnight, or when the app is seen again elsewhere or later. */
@Composable
internal fun rememberToday(): Long {
    var start by remember { mutableLongStateOf(startOf(today())) }
    LifecycleResumeEffect(Unit) {
        start = startOf(today())
        onPauseOrDispose {}
    }
    LaunchedEffect(start) {
        while (startOf(today()) == start) {
            // Not always 24 hours later, and the clock may be set while it waits.
            val left = startOf(today() + 1) - Clock.System.now().toEpochMilliseconds()
            delay(left.coerceAtLeast(1_000))
        }
        start = startOf(today())
    }
    return start
}

/** Newest first, as they come. */
internal fun byDay(played: List<Played>): Map<Long, List<Played>> = played.groupBy {
    dayOf(it.atMs)
}

@Composable
internal fun dayName(day: Long): String =
    when (val ago = today() - day) {
        0L -> stringResource(Res.string.today)
        1L -> stringResource(Res.string.yesterday)
        else -> nameOf(day, near = ago in 2..6)
    }
