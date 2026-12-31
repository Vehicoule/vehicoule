package org.vehicoule.engine

import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables

// The time of the last clear in older libraries: any number does, as long as each clear changes it.
private const val Cleared = "history_cleared_at"

/** Another one each time the history is cleared. Not a time: the clock of a phone can go back. */
internal fun Tables.historyGeneration(): Long =
    settingQueries.setting(Cleared).executeAsOneOrNull()?.toLong() ?: 0

/**
 * Once it has sounded for 30 seconds, then again with the final time. What started before the
 * history was cleared, in another [generation], never comes back in it.
 */
internal fun Tables.recordPlay(
    item: ItemId,
    startedAtMs: Long,
    playedMs: Long,
    generation: Long = historyGeneration(),
) {
    if (generation == historyGeneration()) playQueries.record(item.value, startedAtMs, playedMs)
}

internal fun Tables.clearPlays(universe: Universe) {
    playQueries.clearPlays(universe.name.lowercase())
    settingQueries.setSetting(Cleared, "${historyGeneration() + 1}")
}
