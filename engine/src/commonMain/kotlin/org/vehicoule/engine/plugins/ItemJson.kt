package org.vehicoule.engine.plugins

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.Page
import org.vehicoule.api.Place

/**
 * What a plugin gave, written as it gives it: [parseItemList] reads it back, with the same checks.
 * What did not come from a plugin is left out.
 */
internal fun itemListJson(items: List<Item>): JsonObject = buildJsonObject {
    put("items", JsonArray(items.mapNotNull(::itemJson)))
}

/** For [parsePage]. */
internal fun pageJson(page: Page): JsonObject = buildJsonObject {
    put(
        "rows",
        JsonArray(
            page.rows.map { row ->
                buildJsonObject {
                    put("title", row.title)
                    put("items", JsonArray(row.items.mapNotNull(::itemJson)))
                    val more = row.more as? Place.Inside
                    more?.let { put("more", it.source.id) }
                }
            },
        ),
    )
    put(
        "categories",
        JsonArray(
            page.categories.map { category ->
                buildJsonObject {
                    put("id", category.place.source.id)
                    put("title", category.place.title)
                    putCover(category.cover)
                }
            },
        ),
    )
    page.next?.let { put("next", it.value) }
}

private fun itemJson(item: Item): JsonObject? {
    val source = item.source ?: return null
    return buildJsonObject {
        // Title, creators, duration, codes and parent.
        wantedJson(item, source.plugin).forEach { (name, value) -> put(name, value) }
        put("id", source.id)
        put("universe", item.universe.name.lowercase())
        put("kind", item.kind.name.lowercase())
        item.section?.let { put("section", it.name.lowercase()) }
        item.year?.let { put("year", it) }
        item.number?.let { put("number", it) }
        item.group?.let { put("group", it) }
        item.count?.let { put("count", it) }
        item.explicit?.let { put("explicit", JsonPrimitive(it)) }
        putCover(item.cover)
    }
}

private fun JsonObjectBuilder.putCover(cover: Cover?) {
    if (cover == null) return
    put(
        "cover",
        buildJsonObject {
            put("url", cover.large)
            cover.small?.let { put("small", it) }
        },
    )
}
