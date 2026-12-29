package org.vehicoule.engine.plugins

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.vehicoule.api.Answer
import org.vehicoule.api.Category
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Parent
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Row
import org.vehicoule.api.Section
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.codes
import org.vehicoule.engine.itemId

private const val MAX_TEXT = 1_000
private const val MAX_DESCRIPTION = 20_000
private const val MAX_LYRICS = 200_000
private const val MAX_ITEMS = 500
private const val MAX_ROWS = 50
private const val MAX_CATEGORIES = 200
private const val MAX_DURATION_MS = 30L * 24 * 3600 * 1000
private const val MAX_NUMBER = 100_000
private const val MAX_YEAR = 9_999
private const val MAX_ID = 1_000
private const val MAX_NEXT = 50_000

internal fun searchQueryJson(query: SearchQuery): JsonObject = buildJsonObject {
    put("text", query.text)
    if (query.kinds.isNotEmpty()) {
        put(
            "kinds",
            buildJsonArray { query.kinds.forEach { add(JsonPrimitive(it.name.lowercase())) } },
        )
    }
    query.like?.let { put("like", wantedJson(it)) }
    query.next?.let { put("next", it.value) }
}

internal fun browseQueryJson(at: At, universe: Universe, next: Next?): JsonObject =
    buildJsonObject {
        when (at) {
            At.Home -> put("at", "home")
            At.Explore -> put("at", "explore")
            is At.Inside -> put("at", buildJsonObject { put("id", at.id) })
        }
        put("universe", universe.name.lowercase())
        next?.let { put("next", it.value) }
    }

internal fun refQueryJson(id: String, kind: Kind, next: Next? = null): JsonObject =
    buildJsonObject {
        put("id", id)
        put("kind", kind.name.lowercase())
        next?.let { put("next", it.value) }
    }

internal fun wantedJson(item: Item): JsonObject = buildJsonObject {
    put("title", item.title)
    if (item.creators.isNotEmpty()) {
        put(
            "creators",
            buildJsonArray {
                for (creator in item.creators) {
                    add(
                        buildJsonObject {
                            put("name", creator.name)
                            creator.source?.let { put("id", it.id) }
                        },
                    )
                }
            },
        )
    }
    item.durationMs?.let { put("durationMs", it) }
    val codeMap = codes(item.codes)
    if (codeMap.isNotEmpty()) {
        put("codes", buildJsonObject { codeMap.forEach { (k, v) -> put(k, v) } })
    }
    item.parent?.let { parent ->
        put(
            "parent",
            buildJsonObject {
                put("title", parent.title)
                parent.source?.let { put("id", it.id) }
            },
        )
    }
}

internal fun parseItemList(element: JsonElement, plugin: Plugin): ItemList? {
    val obj = element as? JsonObject ?: return null
    val array = obj["items"] as? JsonArray ?: return null
    return ItemList(
        items = parseItems(array, plugin),
        next = obj["next"].asJsonString()?.takeIf { it.length in 1..MAX_NEXT }?.let(::Next),
    )
}

internal fun parsePage(element: JsonElement, plugin: Plugin, universe: Universe): Page? {
    val obj = element as? JsonObject ?: return null
    val rowsArray = obj["rows"] as? JsonArray ?: return null
    val rows = parseRows(rowsArray, plugin, universe)
    val categories =
        (obj["categories"] as? JsonArray)?.let { parseCategories(it, plugin, universe) }.orEmpty()
    val next = obj["next"].asJsonString()?.takeIf { it.length in 1..MAX_NEXT }?.let(::Next)
    return Page(rows = rows, categories = categories, next = next)
}

internal fun parseDetails(
    element: JsonElement,
    plugin: Plugin,
    asked: Item,
    next: Next?,
): Details? {
    val obj = element as? JsonObject ?: return null
    val item =
        if (next != null) {
            asked
        } else {
            obj["item"]?.let { parseItem(it, plugin) } ?: return null
        }
    val description =
        obj["description"]
            .asJsonString()
            ?.let { cleanMultiline(it, MAX_DESCRIPTION) }
            ?.takeIf { it.isNotEmpty() }
    val content = obj["content"]?.let { parseItemList(it, plugin) } ?: ItemList(emptyList())
    val rows = (obj["rows"] as? JsonArray)?.let { parseRows(it, plugin, item.universe) }.orEmpty()
    return Details(item = item, description = description, content = content, rows = rows)
}

internal fun parseOpened(element: JsonElement, plugin: Plugin): Answer<Opened> {
    val obj = element as? JsonObject ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val array = obj["files"] as? JsonArray ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val files = ArrayList<OpenedFile>(minOf(array.size, MAX_ITEMS))
    for (entry in array) {
        if (files.size >= MAX_ITEMS) break
        parseOpenedFile(entry, plugin.hosts)?.let { files += it }
    }
    if (files.isEmpty()) return Answer.Failed(Problem.UNAVAILABLE)
    val expiresAtMs = obj["expiresAt"].asJsonLong()?.takeIf { it >= 0 }
    val reading = obj["reading"].asJsonString()?.takeIf { it == "rtl" || it == "vertical" }
    val skips = (obj["skip"] as? JsonArray)?.mapNotNull(::parseSkip)?.take(MAX_ITEMS).orEmpty()
    return Answer.Ok(
        Opened(files = files, expiresAtMs = expiresAtMs, reading = reading, skip = skips),
    )
}

internal fun parseLyrics(element: JsonElement): List<FoundLyrics>? {
    val array = element as? JsonArray ?: return null
    val out = ArrayList<FoundLyrics>(minOf(array.size, MAX_ITEMS))
    for (entry in array) {
        if (out.size >= MAX_ITEMS) break
        val obj = entry as? JsonObject ?: continue
        val title =
            obj["title"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: continue
        val creators =
            (obj["creators"] as? JsonArray)
                ?.mapNotNull { it.asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty) }
                ?.take(MAX_ITEMS)
                .orEmpty()
        val album = obj["album"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
        val durationMs = obj["durationMs"].asJsonLong()?.takeIf { it in 0L..MAX_DURATION_MS }
        val synced =
            obj["synced"]
                .asJsonString()
                ?.let { cleanMultiline(it, MAX_LYRICS) }
                ?.takeIf { it.isNotEmpty() }
        val plain =
            obj["plain"]
                .asJsonString()
                ?.let { cleanMultiline(it, MAX_LYRICS) }
                ?.takeIf { it.isNotEmpty() }
        val instrumental = obj["instrumental"].asJsonBoolean() ?: false
        out +=
            FoundLyrics(
                title = title,
                creators = creators,
                album = album,
                durationMs = durationMs,
                synced = synced,
                plain = plain,
                instrumental = instrumental,
            )
    }
    return out
}

private fun parseItems(array: JsonArray, plugin: Plugin): List<Item> {
    val seen = HashSet<ItemId>()
    val out = ArrayList<Item>(minOf(array.size, MAX_ITEMS))
    for (entry in array) {
        if (out.size >= MAX_ITEMS) break
        val item = parseItem(entry, plugin) ?: continue
        if (seen.add(item.id)) out += item
    }
    return out
}

private fun parseRows(array: JsonArray, plugin: Plugin, universe: Universe): List<Row> {
    val out = ArrayList<Row>(minOf(array.size, MAX_ROWS))
    for (entry in array) {
        if (out.size >= MAX_ROWS) break
        val obj = entry as? JsonObject ?: continue
        val title =
            obj["title"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: continue
        val itemsArray = obj["items"] as? JsonArray ?: continue
        val more =
            obj["more"]
                .asJsonString()
                ?.takeIf { it.isNotEmpty() }
                ?.let {
                    Place.Inside(universe, title, Source(plugin.id, it))
                }
        out += Row(title = title, items = parseItems(itemsArray, plugin), more = more)
    }
    return out
}

private fun parseCategories(
    array: JsonArray,
    plugin: Plugin,
    universe: Universe,
): List<Category> {
    val seen = HashSet<String>()
    val out = ArrayList<Category>(minOf(array.size, MAX_CATEGORIES))
    for (entry in array) {
        if (out.size >= MAX_CATEGORIES) break
        val obj = entry as? JsonObject ?: continue
        val id = obj["id"].asId() ?: continue
        val title =
            obj["title"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: continue
        if (!seen.add(id)) continue
        val cover = obj["cover"]?.let { parseCover(it, plugin.hosts) }
        out += Category(place = Place.Inside(universe, title, Source(plugin.id, id)), cover = cover)
    }
    return out
}

private fun parseItem(element: JsonElement, plugin: Plugin): Item? {
    val obj = element as? JsonObject ?: return null
    val rawId = obj["id"].asId() ?: return null
    val universe = obj["universe"].asJsonString()?.let(::parseUniverse) ?: return null
    val kind = obj["kind"].asJsonString()?.let(::parseKind) ?: return null
    val title =
        obj["title"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: return null
    val source = Source(plugin.id, rawId)
    val creators =
        (obj["creators"] as? JsonArray)
            ?.mapNotNull { entry ->
                val cObj = entry as? JsonObject ?: return@mapNotNull null
                val name =
                    cObj["name"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
                        ?: return@mapNotNull null
                val cid = cObj["id"].asId()
                val cSource = cid?.let { Source(plugin.id, it) }
                Creator(name = name, person = cSource?.let(::itemId), source = cSource)
            }
            ?.take(MAX_ITEMS)
            .orEmpty()
    val parent =
        (obj["parent"] as? JsonObject)?.let { pObj ->
            val pTitle =
                pObj["title"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
                    ?: return@let null
            val pId = pObj["id"].asId()
            val pSource = pId?.let { Source(plugin.id, it) }
            Parent(title = pTitle, id = pSource?.let(::itemId), source = pSource)
        }
    return Item(
        id = itemId(source),
        universe = universe,
        kind = kind,
        title = title,
        section = obj["section"].asJsonString()?.let(::parseSection),
        creators = creators,
        durationMs = obj["durationMs"].asJsonLong()?.takeIf { it in 0L..MAX_DURATION_MS },
        year = obj["year"].asJsonInt()?.takeIf { it in 0..MAX_YEAR },
        cover = obj["cover"]?.let { parseCover(it, plugin.hosts) },
        codes = parseCodes(obj["codes"]),
        parent = parent,
        number = obj["number"].asJsonInt()?.takeIf { it in 0..MAX_NUMBER },
        group = obj["group"].asJsonInt()?.takeIf { it in 0..MAX_NUMBER },
        count = obj["count"].asJsonInt()?.takeIf { it in 0..MAX_NUMBER },
        explicit = obj["explicit"].asJsonBoolean(),
        source = source,
    )
}

private fun parseCover(element: JsonElement, hosts: List<String>): Cover? {
    val obj = element as? JsonObject ?: return null
    val large = obj["url"].asJsonString()?.takeIf { isAllowedHttpsUrl(it, hosts) } ?: return null
    val small = obj["small"].asJsonString()?.takeIf { isAllowedHttpsUrl(it, hosts) }
    return Cover(large = large, small = small)
}

private fun parseCodes(element: JsonElement?): Codes {
    val obj = element as? JsonObject ?: return Codes()
    fun code(key: String): String? =
        obj[key].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
    return Codes(
        isrc = code("isrc"),
        upc = code("upc"),
        isbn = code("isbn"),
        imdb = code("imdb"),
        tmdb = code("tmdb"),
        musicbrainz = code("musicbrainz"),
    )
}

private fun parseOpenedFile(element: JsonElement, hosts: List<String>): OpenedFile? {
    val obj = element as? JsonObject ?: return null
    val url = obj["url"].asJsonString()?.takeIf { isAllowedHttpsUrl(it, hosts) } ?: return null
    val mime =
        obj["mime"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: return null
    val role = obj["role"].asJsonString()?.let(::parseRole) ?: return null
    val headers =
        (obj["headers"] as? JsonObject)
            ?.entries
            ?.mapNotNull { (k, v) ->
                val value = v.asJsonString() ?: return@mapNotNull null
                if (k.isBlank() || '\r' in k || '\n' in k || '\r' in value || '\n' in value) {
                    return@mapNotNull null
                }
                k to value
            }
            ?.toMap()
            .orEmpty()
    return OpenedFile(
        url = url,
        mime = mime,
        role = role,
        headers = headers,
        bytes = obj["bytes"].asJsonLong()?.takeIf { it >= 0 },
        bitrate = obj["bitrate"].asJsonInt()?.takeIf { it >= 0 },
        codec = obj["codec"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() },
        width = obj["width"].asJsonInt()?.takeIf { it in 0..MAX_NUMBER },
        height = obj["height"].asJsonInt()?.takeIf { it in 0..MAX_NUMBER },
        language = obj["language"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() },
        label = obj["label"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() },
    )
}

private fun parseSkip(element: JsonElement): Skip? {
    val obj = element as? JsonObject ?: return null
    val part =
        obj["part"].asJsonString()?.takeIf { it == "intro" || it == "credits" } ?: return null
    val fromMs = obj["fromMs"].asJsonLong()?.takeIf { it in 0L..MAX_DURATION_MS } ?: return null
    val toMs =
        obj["toMs"].asJsonLong()?.takeIf { it in (fromMs + 1)..MAX_DURATION_MS } ?: return null
    return Skip(part = part, fromMs = fromMs, toMs = toMs)
}

internal fun parseUniverse(name: String): Universe? =
    when (name) {
        "music" -> Universe.MUSIC
        "video" -> Universe.VIDEO
        "books" -> Universe.BOOKS
        else -> null
    }

private fun parseKind(name: String): Kind? =
    when (name) {
        "track" -> Kind.TRACK
        "album" -> Kind.ALBUM
        "playlist" -> Kind.PLAYLIST
        "film" -> Kind.FILM
        "series" -> Kind.SERIES
        "season" -> Kind.SEASON
        "episode" -> Kind.EPISODE
        "book" -> Kind.BOOK
        "chapter" -> Kind.CHAPTER
        "person" -> Kind.PERSON
        else -> null
    }

private fun parseSection(name: String): Section? =
    when (name) {
        "anime" -> Section.ANIME
        "comic" -> Section.COMIC
        "manga" -> Section.MANGA
        else -> null
    }

private fun parseRole(name: String): Role? =
    when (name) {
        "media" -> Role.MEDIA
        "video" -> Role.VIDEO
        "audio" -> Role.AUDIO
        "subtitle" -> Role.SUBTITLE
        "document" -> Role.DOCUMENT
        "page" -> Role.PAGE
        else -> null
    }

internal fun cleanText(text: String, maxLen: Int = MAX_TEXT): String =
    text.filterNot { it.isHidden() }.take(maxLen)

internal fun cleanMultiline(text: String, maxLen: Int): String =
    text.replace("\r\n", "\n").filterNot { it.isHidden() && it != '\n' }.take(maxLen)

/** Controls, and those that change the direction of the text to disguise it. */
private fun Char.isHidden() =
    isISOControl() || this in '\u202a'..'\u202e' || this in '\u2066'..'\u2069'

private fun JsonElement?.asId(): String? =
    asJsonString()?.takeIf { it.length in 1..MAX_ID && it.none(Char::isISOControl) }

internal fun JsonElement?.asJsonString(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.asJsonBoolean(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

internal fun JsonElement?.asJsonLong(): Long? {
    val p = (this as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    p.longOrNull?.let {
        return it
    }
    val d = p.doubleOrNull ?: return null
    if (!d.isFinite()) return null
    if (d < Long.MIN_VALUE.toDouble() || d > Long.MAX_VALUE.toDouble()) return null
    return d.toLong()
}

internal fun JsonElement?.asJsonInt(): Int? =
    asJsonLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
