package org.vehicoule.engine.library

import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.Playable
import org.vehicoule.engine.known

/**
 * What is on the device now, else [Problem.NOT_FOUND]: a finished download, then a file of the
 * user. Without [downloads], only the second.
 */
internal class FileOpener(
    private val database: Database,
    private val downloads: OwnFiles? = null,
) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val media =
            database.use {
                val id = known(item)?.value ?: return@use null
                downloads?.let { files ->
                    downloadsQueries.playable(id).executeAsOneOrNull()?.let {
                        Media(files.location(it.name), mime = it.mime)
                    }
                } ?: folderQueries.firstPresentFile(id).executeAsOneOrNull()?.let { Media(it) }
            } ?: return Answer.Failed(Problem.NOT_FOUND)
        return Answer.Ok(Playable(media))
    }
}
