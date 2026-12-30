package org.vehicoule.engine.sharing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Universe

/**
 * One line of `links.json`, which the web page reads too. The links were not made by this code, and
 * never change: people already sent some.
 */
internal class Example(
    val name: String,
    val title: String?,
    val link: String,
    val items: List<Item>,
)

internal val Examples: List<Example> by lazy {
    val text = checkNotNull(Example::class.java.getResource("/links.json")).readText()
    Json.parseToJsonElement(text).jsonObject.getValue("links").jsonArray.map { line ->
        val example = line.jsonObject
        Example(
            name = checkNotNull(example.text("name")),
            title = example.text("title"),
            link = checkNotNull(example.text("link")),
            items =
                example.getValue("items").jsonArray.mapIndexed { i, item ->
                    item(ItemId("${example.text("name")} $i"), item.jsonObject)
                },
        )
    }
}

internal fun example(name: String) = Examples.single { it.name == name }

private fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull

private fun item(id: ItemId, means: JsonObject): Item {
    val codes = means["codes"]?.jsonObject
    return Item(
        id = id,
        universe = Universe.valueOf(checkNotNull(means.text("universe")).uppercase()),
        kind = Kind.valueOf(checkNotNull(means.text("kind")).uppercase()),
        title = checkNotNull(means.text("title")),
        section = means.text("section")?.let { Section.valueOf(it.uppercase()) },
        creators = means["creators"]?.jsonArray.orEmpty().map { Creator(it.jsonPrimitive.content) },
        durationMs = means["durationMs"]?.jsonPrimitive?.long,
        year = means["year"]?.jsonPrimitive?.int,
        codes =
            Codes(
                isrc = codes?.text("isrc"),
                upc = codes?.text("upc"),
                isbn = codes?.text("isbn"),
                imdb = codes?.text("imdb"),
                tmdb = codes?.text("tmdb"),
                musicbrainz = codes?.text("musicbrainz"),
            ),
        parent = means.text("parent")?.let(::Parent),
        number = means["number"]?.jsonPrimitive?.int,
        group = means["group"]?.jsonPrimitive?.int,
        count = means["count"]?.jsonPrimitive?.int,
    )
}
