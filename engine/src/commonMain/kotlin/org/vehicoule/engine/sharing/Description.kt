package org.vehicoule.engine.sharing

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Universe
import org.vehicoule.engine.codes
import org.vehicoule.engine.namedId
import org.vehicoule.engine.plugins.asJsonString
import org.vehicoule.engine.plugins.cleanText

internal const val MAX_DURATION_MS = 30L * 24 * 3600 * 1000
internal const val MAX_NUMBER = 100_000
internal const val MAX_YEAR = 9_999
internal const val MAX_ID = 1_000
internal const val MAX_CREATORS = 500

@OptIn(ExperimentalSerializationApi::class)
internal val exchangeJson = Json {
    maxNestingDepth = 64
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

// Field and code order, escaping and the prefix are part of the v1 ID, even in a list.
internal fun JsonObjectBuilder.describe(item: Item) {
    put("u", universeCode(item.universe))
    put("k", kindCode(item.kind))
    item.section?.let { put("s", sectionCode(it)) }
    put("t", item.title)
    val creators =
        item.creators.mapNotNull { it.name.takeIf(String::isNotEmpty)?.let(::JsonPrimitive) }
    if (creators.isNotEmpty()) put("c", JsonArray(creators))
    item.durationMs?.takeIf { it in 0L..MAX_DURATION_MS }?.let { put("l", it) }
    item.year?.takeIf { it in 0..MAX_YEAR }?.let { put("y", it) }
    val codes = codes(item.codes).filterValues(String::isNotEmpty)
    if (codes.isNotEmpty()) put("i", JsonObject(codes.mapValues { JsonPrimitive(it.value) }))
    item.parent?.title?.takeIf(String::isNotEmpty)?.let { put("p", it) }
    item.number?.takeIf { it in 0..MAX_NUMBER }?.let { put("n", it) }
    item.group?.takeIf { it in 0..MAX_NUMBER }?.let { put("g", it) }
    item.count?.takeIf { it in 0..MAX_NUMBER }?.let { put("x", it) }
    item.explicit?.let { put("z", if (it) 1 else 0) }
}

internal fun description(item: Item) = buildJsonObject { describe(item) }

internal fun descriptionId(item: Item): ItemId = namedId("desc:${description(item)}")

/**
 * Parses one compact description object; returns null if required fields are missing or invalid.
 */
internal fun parseDescription(obj: JsonObject, id: ItemId): Item? {
    val universe = obj["u"].asJsonString()?.let(::universeFromCode) ?: return null
    val kind = obj["k"].asJsonString()?.let(::kindFromCode) ?: return null
    val title = obj["t"].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty) ?: return null
    val section = obj["s"].asJsonString()?.let(::sectionFromCode)
    val creators =
        (obj["c"] as? JsonArray)
            ?.asSequence()
            ?.mapNotNull { it.asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty) }
            ?.take(MAX_CREATORS)
            ?.map { Creator(it) }
            ?.toList()
            .orEmpty()
    val durationMs = obj["l"].asExactLong()?.takeIf { it in 0L..MAX_DURATION_MS }
    val year = obj["y"].asExactInt()?.takeIf { it in 0..MAX_YEAR }
    val codes = parseDescriptionCodes(obj["i"])
    val parent =
        obj["p"].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty)?.let(::Parent)
    val number = obj["n"].asExactInt()?.takeIf { it in 0..MAX_NUMBER }
    val group = obj["g"].asExactInt()?.takeIf { it in 0..MAX_NUMBER }
    val count = obj["x"].asExactInt()?.takeIf { it in 0..MAX_NUMBER }
    val explicit =
        when (obj["z"].asExactLong()) {
            1L -> true
            0L -> false
            else -> null
        }
    return Item(
        id = id,
        universe = universe,
        kind = kind,
        title = title,
        section = section,
        creators = creators,
        durationMs = durationMs,
        year = year,
        codes = codes,
        parent = parent,
        number = number,
        group = group,
        count = count,
        explicit = explicit,
    )
}

private fun parseDescriptionCodes(element: JsonElement?): Codes {
    val obj = element as? JsonObject ?: return Codes()
    fun code(name: String): String? =
        obj[name].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty)
    return Codes(
        isrc = code("isrc"),
        upc = code("upc"),
        isbn = code("isbn"),
        imdb = code("imdb"),
        tmdb = code("tmdb"),
        musicbrainz = code("musicbrainz"),
    )
}

internal fun parseJsonObjectSafely(bytes: ByteArray): JsonObject? =
    try {
        exchangeJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
            as? JsonObject
    } catch (_: Exception) {
        null
    }

internal fun universeCode(universe: Universe): String =
    when (universe) {
        Universe.MUSIC -> "m"
        Universe.VIDEO -> "v"
        Universe.BOOKS -> "b"
    }

internal fun universeFromCode(code: String): Universe? =
    when (code) {
        "m" -> Universe.MUSIC
        "v" -> Universe.VIDEO
        "b" -> Universe.BOOKS
        else -> null
    }

internal fun kindCode(kind: Kind): String =
    when (kind) {
        Kind.TRACK -> "t"
        Kind.ALBUM -> "a"
        Kind.PLAYLIST -> "l"
        Kind.FILM -> "f"
        Kind.SERIES -> "s"
        Kind.SEASON -> "n"
        Kind.EPISODE -> "e"
        Kind.BOOK -> "b"
        Kind.CHAPTER -> "c"
        Kind.PERSON -> "p"
    }

internal fun kindFromCode(code: String): Kind? =
    when (code) {
        "t" -> Kind.TRACK
        "a" -> Kind.ALBUM
        "l" -> Kind.PLAYLIST
        "f" -> Kind.FILM
        "s" -> Kind.SERIES
        "n" -> Kind.SEASON
        "e" -> Kind.EPISODE
        "b" -> Kind.BOOK
        "c" -> Kind.CHAPTER
        "p" -> Kind.PERSON
        else -> null
    }

internal fun sectionCode(section: Section): String =
    when (section) {
        Section.ANIME -> "a"
        Section.COMIC -> "c"
        Section.MANGA -> "m"
    }

internal fun sectionFromCode(code: String): Section? =
    when (code) {
        "a" -> Section.ANIME
        "c" -> Section.COMIC
        "m" -> Section.MANGA
        else -> null
    }

internal fun JsonElement?.asExactLong(): Long? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

internal fun JsonElement?.asExactInt(): Int? =
    asExactLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
