package org.vehicoule.engine.library

import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.known

/** The file of an item that is on the device now, else [Problem.NOT_FOUND]. */
internal class FileOpener(private val database: Database) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val location =
            database.use {
                known(item)?.let { folderQueries.firstPresentFile(it.value).executeAsOneOrNull() }
            } ?: return Answer.Failed(Problem.NOT_FOUND)
        return Answer.Ok(Playable(Media(location)))
    }
}
