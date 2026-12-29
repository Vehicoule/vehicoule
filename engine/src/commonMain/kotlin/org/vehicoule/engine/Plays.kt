package org.vehicoule.engine

import org.vehicoule.api.ItemId
import org.vehicoule.engine.db.Tables

private const val ClearedAt = "history_cleared_at"

/**
 * Once it has sounded for 30 seconds, then again with the final time. What started before the
 * history was cleared never comes back in it.
 */
internal fun Tables.recordPlay(item: ItemId, startedAtMs: Long, playedMs: Long) {
    val clearedAt = settingQueries.setting(ClearedAt).executeAsOneOrNull()?.toLong() ?: 0
    if (startedAtMs > clearedAt) playQueries.record(item.value, startedAtMs, playedMs)
}

internal fun Tables.clearPlays(nowMs: Long) {
    playQueries.clearPlays()
    settingQueries.setSetting(ClearedAt, "$nowMs")
}
