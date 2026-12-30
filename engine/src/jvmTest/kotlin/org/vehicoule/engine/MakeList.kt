package org.vehicoule.engine

import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Library
import org.vehicoule.api.Universe

/** A list that a test needs: there is always space for it. */
internal suspend fun Library.makeList(
    universe: Universe,
    title: String,
    items: List<Item> = emptyList(),
): ItemId = (createList(universe, title, items) as Answer.Ok).value
