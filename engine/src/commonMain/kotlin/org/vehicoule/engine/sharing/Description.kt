package org.vehicoule.engine.sharing

import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.vehicoule.api.Codes
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Section
import org.vehicoule.api.Universe
import org.vehicoule.engine.codes
import org.vehicoule.engine.plugins.asJsonString
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.sha256

internal const val MAX_DURATION_MS = 30L * 24 * 3600 * 1000
internal const val MAX_NUMBER = 100_000
internal const val MAX_YEAR = 9_999
internal const val MAX_ID = 1_000
internal const val MAX_URL = 2_048
private const val MAX_CREATORS = 500
private const val MAX_JSON_DEPTH = 64

/** Writes the compact description fields of [item] inside an open JSON object (no braces). */
internal fun StringBuilder.appendDescriptionFields(item: Item) {
    append("\"u\":")
    appendJsonString(universeCode(item.universe))
    append(",\"k\":")
    appendJsonString(kindCode(item.kind))
    item.section?.let {
        append(",\"s\":")
        appendJsonString(sectionCode(it))
    }
    append(",\"t\":")
    appendJsonString(item.title)
    val creatorNames = item.creators.mapNotNull { it.name.takeIf(String::isNotEmpty) }
    if (creatorNames.isNotEmpty()) {
        append(",\"c\":[")
        creatorNames.forEachIndexed { index, name ->
            if (index > 0) append(',')
            appendJsonString(name)
        }
        append(']')
    }
    item.durationMs
        ?.takeIf { it in 0L..MAX_DURATION_MS }
        ?.let {
            append(",\"l\":")
            append(it)
        }
    item.year
        ?.takeIf { it in 0..MAX_YEAR }
        ?.let {
            append(",\"y\":")
            append(it)
        }
    val nonEmptyCodes = codes(item.codes).filterValues(String::isNotEmpty)
    if (nonEmptyCodes.isNotEmpty()) {
        append(",\"i\":{")
        var first = true
        for ((name, value) in nonEmptyCodes) {
            if (!first) append(',')
            first = false
            appendJsonString(name)
            append(':')
            appendJsonString(value)
        }
        append('}')
    }
    item.parent?.title?.takeIf(String::isNotEmpty)?.let {
        append(",\"p\":")
        appendJsonString(it)
    }
    item.number
        ?.takeIf { it in 0..MAX_NUMBER }
        ?.let {
            append(",\"n\":")
            append(it)
        }
    item.group
        ?.takeIf { it in 0..MAX_NUMBER }
        ?.let {
            append(",\"g\":")
            append(it)
        }
    item.count
        ?.takeIf { it in 0..MAX_NUMBER }
        ?.let {
            append(",\"x\":")
            append(it)
        }
    item.explicit?.let {
        append(",\"z\":")
        append(if (it) 1 else 0)
    }
}

internal fun Item.toDescriptionJsonString(): String = buildString {
    append('{')
    appendDescriptionFields(this@toDescriptionJsonString)
    append('}')
}

/** Deterministic UUID v8 derived only from the canonical description fields. */
internal fun descriptionId(item: Item): ItemId {
    val canonical = "desc:${item.toDescriptionJsonString()}"
    val bytes = sha256(canonical.encodeToByteArray()).copyOf(16)
    bytes[6] = (bytes[6].toInt() and 0x0f or 0x80).toByte()
    bytes[8] = (bytes[8].toInt() and 0x3f or 0x80).toByte()
    return ItemId(Uuid.fromByteArray(bytes).toString())
}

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

/**
 * Decodes UTF-8 strictly, refuses overly deep JSON before parsing (avoids StackOverflowError), and
 * parses a root JSON object.
 */
internal fun parseJsonObjectSafely(bytes: ByteArray): JsonObject? {
    val text =
        runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            ?: return null
    if (exceedsJsonDepth(text, MAX_JSON_DEPTH)) return null
    return runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
}

private fun exceedsJsonDepth(text: String, maxDepth: Int): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (ch in text) {
        if (inString) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true else if (ch == '"') inString = false
            continue
        }
        when (ch) {
            '"' -> inString = true
            '{',
            '[' -> {
                depth++
                if (depth > maxDepth) return true
            }
            '}',
            ']' -> depth--
        }
    }
    return false
}

internal fun StringBuilder.appendJsonString(value: String) {
    append('"')
    for (ch in value) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else ->
                if (ch.code < 0x20) {
                    append("\\u00")
                    append(HEX[(ch.code ushr 4) and 0xf])
                    append(HEX[ch.code and 0xf])
                } else {
                    append(ch)
                }
        }
    }
    append('"')
}

private const val HEX = "0123456789abcdef"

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
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

internal fun JsonElement?.asExactInt(): Int? =
    asExactLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

internal fun JsonElement?.asExactBoolean(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

internal fun JsonElement?.asFiniteDouble(): Double? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf(Double::isFinite)

internal fun JsonElement?.asValidId(): String? =
    asJsonString()?.takeIf { it.length in 1..MAX_ID && cleanText(it, MAX_ID) == it }

internal fun isValidHttpsUrl(url: String): Boolean {
    if (!url.startsWith("https://") || url.length > MAX_URL) return false
    if (url.any { it.isISOControl() }) return false
    val rest = url.substring("https://".length)
    val host = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    return host.isNotEmpty() && host.none { it.isWhitespace() }
}
