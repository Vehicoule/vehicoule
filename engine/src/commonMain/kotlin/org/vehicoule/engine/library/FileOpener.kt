package org.vehicoule.engine.library

import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.engine.Database
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable

/** The file of an item that is on the device now, else [org.vehicoule.api.Problem.NOT_FOUND]. */
internal class FileOpener(private val database: Database) : Opener {
    override suspend fun open(item: ItemId, fresh: Boolean): Answer<Playable> = TODO()
}
