package org.vehicoule.engine.library

import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Talk
import org.vehicoule.engine.known

/**
 * What is on the device now, else [Problem.NOT_FOUND]: a finished download, then a file of the
 * user. Without [downloads], only the second.
 */
internal class FileOpener(
    private val database: Database,
    private val downloads: OwnFiles? = null,
    private val missing: (ItemId) -> Unit = {},
) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        var talk = emptyList<Talk>()
        val (id, file, local) =
            database.read {
                val id = known(item)?.value ?: return@read null
                val file = downloads?.let { downloadsQueries.playable(id).executeAsOneOrNull() }
                if (file != null)
                    talk = downloadsQueries.talk(id) { from, to -> Talk(from, to) }.executeAsList()
                Triple(ItemId(id), file, folderQueries.firstPresentFile(id).executeAsOneOrNull())
            } ?: return Answer.Failed(Problem.NOT_FOUND)
        if (downloads != null && file != null) {
            if (file.bytes != null && downloads.size(file.name) == file.bytes)
                return Answer.Ok(
                    Playable(Media(downloads.location(file.name), mime = file.mime), talk = talk),
                )
            missing(id)
        }
        return if (local != null) Answer.Ok(Playable(Media(local)))
        else Answer.Failed(Problem.NOT_FOUND)
    }
}
