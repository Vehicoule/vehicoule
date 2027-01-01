package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.album_count
import org.vehicoule.app.res.gigabytes
import org.vehicoule.app.res.hours
import org.vehicoule.app.res.item_count
import org.vehicoule.app.res.kilobytes
import org.vehicoule.app.res.list_count
import org.vehicoule.app.res.megabytes
import org.vehicoule.app.res.minutes
import org.vehicoule.app.res.point
import org.vehicoule.app.res.problem_full
import org.vehicoule.app.res.problem_missing
import org.vehicoule.app.res.problem_offline
import org.vehicoule.app.res.problem_source
import org.vehicoule.app.res.thousands
import org.vehicoule.app.res.track_count

/** 5:08, or 1:02:03. */
internal fun time(ms: Long): String {
    val seconds = ms / 1000
    fun two(value: Long) = "$value".padStart(2, '0')
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return if (hours == 0L) "$minutes:${two(seconds % 60)}"
    else "$hours:${two(minutes)}:${two(seconds % 60)}"
}

/** Null when one of them does not say how long it is: the sum would be wrong. */
internal fun lasting(items: List<Item>): Long? =
    items.sumOf { it.durationMs ?: return null }.takeIf { it > 0 }

/** How long a whole album lasts: 55 min, or 1 h 38. */
@Composable
internal fun length(ms: Long): String {
    val minutes = ((ms + 30_000) / 60_000).coerceAtLeast(1).toInt()
    return if (minutes < 60) stringResource(Res.string.minutes, minutes)
    else stringResource(Res.string.hours, minutes / 60, "${minutes % 60}".padStart(2, '0'))
}

@Composable
internal fun trackCount(count: Int) =
    pluralStringResource(Res.plurals.track_count, count, grouped(count))

@Composable
internal fun albumCount(count: Int) =
    pluralStringResource(Res.plurals.album_count, count, grouped(count))

@Composable
internal fun itemCount(count: Int) =
    pluralStringResource(Res.plurals.item_count, count, grouped(count))

@Composable
internal fun listCount(count: Int) =
    pluralStringResource(Res.plurals.list_count, count, grouped(count))

/** 8.2 GB, or 48 MB. */
@Composable
internal fun size(bytes: Long): String {
    val (unit, name) =
        when {
            bytes >= 1_000_000_000 -> 1_000_000_000L to Res.string.gigabytes
            bytes >= 1_000_000 -> 1_000_000L to Res.string.megabytes
            else -> 1_000L to Res.string.kilobytes
        }
    val (whole, tenth) = tenths(bytes, unit)
    return stringResource(
        name,
        if (tenth == 0L || whole >= 100) "$whole"
        else "$whole${stringResource(Res.string.point)}$tenth",
    )
}

/** Cut and not rounded: 999.9 MB never becomes 1000. */
internal fun tenths(bytes: Long, unit: Long): Pair<Long, Long> {
    val all = bytes.coerceAtLeast(0) / (unit / 10)
    return all / 10 to all % 10
}

/** 20,000 in English, 20 000 in French. */
@Composable
private fun grouped(count: Int): String {
    val mark = stringResource(Res.string.thousands)
    return "$count".reversed().chunked(3).joinToString(mark.reversed()).reversed()
}

internal val Item.by: String?
    get() = creators.takeIf { it.isNotEmpty() }?.joinToString { it.name }

@Composable internal fun words(problem: Problem) = stringResource(problem.why)

internal val Problem.why
    get() =
        when (this) {
            Problem.OFFLINE -> Res.string.problem_offline
            Problem.NOT_FOUND,
            Problem.UNAVAILABLE -> Res.string.problem_missing
            Problem.NO_SPACE -> Res.string.problem_full
            Problem.TOO_MANY_REQUESTS,
            Problem.PLUGIN_FAILED -> Res.string.problem_source
        }
