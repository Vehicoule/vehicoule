package org.vehicoule.engine

import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables

// The time of the last clear in older libraries: any number does, as long as each clear changes it.
private const val Cleared = "history_cleared_at"

private fun cleared(universe: Universe) = "history_cleared_${universe.name.lowercase()}"

/** Another one each time that history is cleared. Not a time: the clock of a phone can go back. */
internal fun Tables.historyGeneration(universe: Universe): Long =
    listOf(cleared(universe), Cleared).firstNotNullOfOrNull {
        settingQueries.setting(it).executeAsOneOrNull()?.toLong()
    } ?: 0

/** Once it has sounded for 30 seconds, then again with the final time. */
internal fun Tables.recordPlay(item: ItemId, startedAtMs: Long, playedMs: Long) {
    playQueries.record(item.value, startedAtMs, playedMs)
}

/**
 * What started before the history of [universe] was cleared, in another [generation], never comes
 * back in it.
 */
internal fun Tables.recordPlay(
    item: ItemId,
    startedAtMs: Long,
    playedMs: Long,
    universe: Universe,
    generation: Long,
) {
    if (generation == historyGeneration(universe)) recordPlay(item, startedAtMs, playedMs)
}

internal fun Tables.clearPlays(universe: Universe) {
    playQueries.clearPlays(universe.name.lowercase())
    settingQueries.setSetting(cleared(universe), "${historyGeneration(universe) + 1}")
}
