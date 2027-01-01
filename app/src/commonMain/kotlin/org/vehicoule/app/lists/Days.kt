package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import kotlin.time.Clock
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Played
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.today
import org.vehicoule.app.res.yesterday

/** The day of a moment where the user is, as a number that grows by one each day. */
internal expect fun dayOf(ms: Long): Long

/** As people say it, in the language of the app: Saturday, then December 12, 2026. */
internal expect fun nameOf(day: Long, near: Boolean): String

/** 21:04, as the device writes it. */
internal expect fun timeOf(ms: Long): String

private fun today() = dayOf(Clock.System.now().toEpochMilliseconds())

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
