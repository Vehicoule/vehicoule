package org.vehicoule.engine

import org.vehicoule.engine.db.ItemQueries

/** Index the stored parent, which may have been filled by an earlier, more complete result. */
internal fun ItemQueries.index(creators: String, id: String) {
    val parent = indexParent(id).executeAsOneOrNull().orEmpty()
    indexFolded(fold(creators), fold(parent), id)
}
