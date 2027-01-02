package org.vehicoule.engine

import org.vehicoule.api.ItemId
import org.vehicoule.engine.db.Tables

/**
 * [old] is surely the same as [new]: what the user did with either is now on [new], and the ID of
 * [old] leads there for ever. What [new] says about itself does not change.
 *
 * False, and nothing done, when [old] has a download: its files are written under its ID.
 */
internal fun Tables.merge(old: ItemId, new: ItemId): Boolean {
    if (old == new || mergeQueries.hasDownload(old.value).executeAsOne()) return false
    val from = old.value
    val to = new.value
    mergeQueries.run {
        marks(new = to, old = from)
        progress(new = to, old = from)
        plays(new = to, old = from)
        entries(new = to, old = from)
        pins(new = to, old = from)
        queue(new = to, old = from)
        sources(new = to, old = from)
        files(new = to, old = from)
        folderItems(new = to, old = from)
        children(new = to, old = from)
        persons(new = to, old = from)
        groups(new = to, old = from)
        reasons(new = to, old = from)
        reasonItems(new = to, old = from)
        earlier(new = to, old = from)
        codes(new = to, old = from)
        lyrics(new = to, old = from)
    }
    itemQueries.delete(from)
    mergeQueries.remember(old = from, new = to)
    return true
}
