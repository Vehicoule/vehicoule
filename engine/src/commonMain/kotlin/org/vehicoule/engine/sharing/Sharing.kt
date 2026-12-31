package org.vehicoule.engine.sharing

import kotlin.io.encoding.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Problem
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Source
import org.vehicoule.engine.Database
import org.vehicoule.engine.Described
import org.vehicoule.engine.Match
import org.vehicoule.engine.codes
import org.vehicoule.engine.compare
import org.vehicoule.engine.deflateRaw
import org.vehicoule.engine.inflateRaw
import org.vehicoule.engine.items
import org.vehicoule.engine.known
import org.vehicoule.engine.library.readEntries
import org.vehicoule.engine.online.possibleCores
import org.vehicoule.engine.partKinds
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.asJsonString
import org.vehicoule.engine.plugins.cleanText

private const val HTTPS_PREFIX = "https://vehicoule.github.io/#1"
private const val APP_PREFIX = "vehicoule://open#1"
private const val MAX_LINK_LENGTH = 2_000
private const val MAX_LINK_BYTES = 1 shl 20
private const val MAX_LINK_ITEMS = 1_000
private const val MAX_FILE_BYTES = 5 shl 20
private const val MAX_FILE_ITEMS = 10_000
private const val MAX_ONLINE_PLAYLIST_ITEMS = 500
private const val MAX_PLAYLIST_PAGES = 500
private const val MAX_ENCODED_LINK_CHARS = 4_096
private const val FILE_EXTENSION = ".vehicoule"
private const val MAX_STEM_UTF8_BYTES = 255 - FILE_EXTENSION.length

private val UrlBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

internal class Sharer(
    private val database: Database,
    private val plugins: LocalPlugins?,
    private val runner: PluginRunner?,
) {
    suspend fun share(item: Item): Answer<Shared> {
        if (item.kind == Kind.PLAYLIST) return shareOnlinePlaylist(item)
        return encodeSharedItem(item)
    }

    suspend fun shareList(list: ItemId): Answer<Shared> {
        val loaded =
            database.use {
                val info =
                    backupQueries.listInfo(list.value).executeAsOneOrNull() ?: return@use null
                val count = backupQueries.listEntryCount(list.value).executeAsOne()
                if (count > MAX_FILE_ITEMS) return@use info.title to null
                info.title to readEntries(list).map { it.item }
            } ?: return Answer.Failed(Problem.NOT_FOUND)
        val (title, listItems) = loaded
        if (listItems == null) return Answer.Failed(Problem.UNAVAILABLE)
        return encodeSharedList(title, listItems)
    }

    suspend fun receive(link: String): Answer<Received> {
        val trimmed = link.trim()
        val payload =
            when {
                trimmed.startsWith(HTTPS_PREFIX) -> trimmed.substring(HTTPS_PREFIX.length)
                trimmed.startsWith(APP_PREFIX) -> trimmed.substring(APP_PREFIX.length)
                else -> return Answer.Failed(Problem.UNAVAILABLE)
            }
        if (payload.isEmpty() || payload.length > MAX_ENCODED_LINK_CHARS) {
            return Answer.Failed(Problem.UNAVAILABLE)
        }
        if (!isBase64Url(payload)) return Answer.Failed(Problem.UNAVAILABLE)
        val compressed =
            runCatching { UrlBase64.decode(payload) }.getOrNull()
                ?: return Answer.Failed(Problem.UNAVAILABLE)
        val raw =
            inflateRaw(compressed, MAX_LINK_BYTES) ?: return Answer.Failed(Problem.UNAVAILABLE)
        return decodeAndResolve(raw, requireVersion = false, maxItems = MAX_LINK_ITEMS)
    }

    suspend fun receive(file: ByteArray): Answer<Received> {
        if (file.isEmpty() || file.size > MAX_FILE_BYTES) return Answer.Failed(Problem.UNAVAILABLE)
        if (startsWithJsonObject(file)) {
            parseJsonObjectSafely(file)?.let {
                return resolveRoot(it, requireVersion = true, maxItems = MAX_FILE_ITEMS)
            }
        }
        val raw = inflateRaw(file, MAX_FILE_BYTES) ?: return Answer.Failed(Problem.UNAVAILABLE)
        return decodeAndResolve(raw, requireVersion = true, maxItems = MAX_FILE_ITEMS)
    }

    private suspend fun shareOnlinePlaylist(item: Item): Answer<Shared> {
        val localPlugins = plugins ?: return Answer.Failed(Problem.UNAVAILABLE)
        val pluginRunner = runner ?: return Answer.Failed(Problem.UNAVAILABLE)
        val sources =
            database
                .use {
                    known(item)?.let { sourceQueries.of(it.value).executeAsList() }.orEmpty()
                }
                .associate { it.plugin_id to it.external_id } +
                listOfNotNull(item.source).associate { it.plugin to it.id }
        val able = localPlugins.able(item.universe, Ability.DETAILS)
        val target =
            able.firstNotNullOfOrNull { plugin ->
                sources[plugin.id]?.let { externalId -> plugin to externalId }
            }
                ?: return Answer.Failed(
                    if (sources.isEmpty()) Problem.NOT_FOUND else Problem.UNAVAILABLE,
                )
        val (plugin, externalId) = target
        val asked = item.copy(source = Source(plugin.id, externalId))
        val collected = ArrayList<Item>()
        var title = item.title
        var next: Next? = null
        val seenCursors = HashSet<String>()
        var pages = 0
        while (true) {
            pages++
            val details =
                when (val answer = pluginRunner.details(plugin, asked, next = next)) {
                    is Answer.Failed -> return answer
                    is Answer.Ok -> answer.value
                }
            if (pages == 1 && details.item.title.isNotEmpty()) title = details.item.title
            collected += details.content.items.take(MAX_ONLINE_PLAYLIST_ITEMS - collected.size)
            if (collected.size == MAX_ONLINE_PLAYLIST_ITEMS) break
            val cursor = details.content.next ?: break
            if (pages >= MAX_PLAYLIST_PAGES || !seenCursors.add(cursor.value))
                return Answer.Failed(Problem.UNAVAILABLE)
            next = cursor
        }
        return encodeSharedList(title, collected)
    }

    private fun encodeSharedItem(item: Item) = encode(item.title, description(item).toString(), 1)

    private fun encodeSharedList(title: String, items: List<Item>): Answer<Shared> {
        if (items.size > MAX_FILE_ITEMS) return Answer.Failed(Problem.UNAVAILABLE)
        val json = buildString {
            append("""{"t":""")
            append(JsonPrimitive(title))
            append(""","e":[""")
            items.forEachIndexed { index, item ->
                if (index != 0) append(',')
                append(description(item))
                if (length > MAX_FILE_BYTES) return Answer.Failed(Problem.UNAVAILABLE)
            }
            append("]}")
        }
        return encode(title, json, items.size)
    }

    private fun encode(title: String, json: String, count: Int): Answer<Shared> {
        val bytes = json.encodeToByteArray()
        if (count <= MAX_LINK_ITEMS && bytes.size <= MAX_LINK_BYTES) {
            val url = HTTPS_PREFIX + UrlBase64.encode(deflateRaw(bytes))
            if (url.length <= MAX_LINK_LENGTH) return Answer.Ok(Shared.Link(url))
        }
        val header = """{"v":1,""".encodeToByteArray()
        if (bytes.size + header.size - 1 > MAX_FILE_BYTES) return Answer.Failed(Problem.UNAVAILABLE)
        return Answer.Ok(
            Shared.File(safeFileName(title), header + bytes.copyOfRange(1, bytes.size)),
        )
    }

    private suspend fun decodeAndResolve(
        raw: ByteArray,
        requireVersion: Boolean,
        maxItems: Int,
    ): Answer<Received> {
        val root = parseJsonObjectSafely(raw) ?: return Answer.Failed(Problem.UNAVAILABLE)
        return resolveRoot(root, requireVersion, maxItems)
    }

    private suspend fun resolveRoot(
        root: JsonObject,
        requireVersion: Boolean,
        maxItems: Int,
    ): Answer<Received> {
        if (requireVersion && root["v"].asExactLong() != 1L) {
            return Answer.Failed(Problem.UNAVAILABLE)
        }
        val parsed =
            if ("e" in root) {
                val array = root["e"] as? JsonArray ?: return Answer.Failed(Problem.UNAVAILABLE)
                if (array.size > maxItems) return Answer.Failed(Problem.UNAVAILABLE)
                val title =
                    root["t"].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty)
                        ?: return Answer.Failed(Problem.UNAVAILABLE)
                val parsedItems = array.map { entry ->
                    val obj = entry as? JsonObject ?: return Answer.Failed(Problem.UNAVAILABLE)
                    parseDescriptionWithId(obj) ?: return Answer.Failed(Problem.UNAVAILABLE)
                }
                Received(title = title, items = parsedItems)
            } else {
                val item = parseDescriptionWithId(root) ?: return Answer.Failed(Problem.UNAVAILABLE)
                Received(title = null, items = listOf(item))
            }
        val resolved = resolveAgainstLibrary(parsed.items)
        return Answer.Ok(parsed.copy(items = resolved))
    }

    private fun parseDescriptionWithId(obj: JsonObject): Item? {
        val parsed = parseDescription(obj, ItemId("")) ?: return null
        return parsed.copy(id = descriptionId(parsed))
    }

    // Brief reads only: never hold the writer during key extraction or item comparisons.
    private suspend fun resolveAgainstLibrary(received: List<Item>): List<Item> {
        if (received.isEmpty()) return emptyList()
        val wanted = received.mapTo(mutableSetOf()) { it.id.value }
        val receivedKeys = received.map(::candidateKeys)
        val keys = receivedKeys.flatten().toHashSet()
        val universes = received.mapTo(mutableSetOf()) { it.universe.name.lowercase() }
        val kinds = received.mapTo(mutableSetOf()) { it.kind.name.lowercase() }
        val codeNames = received.flatMapTo(mutableSetOf()) { codes(it.codes).keys }

        val (direct, titleRows, codeRows) =
            database.read {
                val merged = mutableMapOf<String, ItemId>()
                for (chunk in wanted.chunked(500)) {
                    for (row in backupQueries.mergedByIds(chunk).executeAsList()) {
                        merged[row.id] = ItemId(row.item_id)
                    }
                }
                val titles = backupQueries.candidateTitles(universes, kinds).executeAsList()
                val codeMatches =
                    if (codeNames.isEmpty()) emptyList()
                    else backupQueries.codesByNames(codeNames).executeAsList()
                Triple(merged, titles, codeMatches)
            }

        val ids = direct.values.toMutableSet()
        for (row in titleRows) {
            if (row.id in wanted) direct[row.id] = ItemId(row.id)
            val kind = Kind.valueOf(row.kind.uppercase())
            val rowKeys = titleKeys(kind, row.title, row.parent_title, row.number?.toInt())
            if (row.id in wanted || rowKeys.any { it in keys }) ids += ItemId(row.id)
        }
        for (row in codeRows) {
            if (codeKey(row.name, row.value_) in keys) ids += ItemId(row.item_id)
        }
        if (ids.isEmpty()) return received

        val candidates = database.read { items(ids.toList()) }
        val byId = candidates.associateBy { it.id }
        val byKey = mutableMapOf<String, MutableList<Described>>()
        for (item in candidates) {
            val described = Described(item)
            for (key in candidateKeys(item)) byKey.getOrPut(key) { mutableListOf() } += described
        }
        return received.mapIndexed { index, item ->
            direct[item.id.value]?.let(byId::get)
                ?: run {
                    val target = Described(item)
                    receivedKeys[index].firstNotNullOfOrNull { key ->
                        byKey[key]?.firstOrNull { compare(target, it) == Match.SURE }?.item
                    }
                }
                ?: item
        }
    }
}

private fun titleKeys(kind: Kind, title: String, parent: String?, number: Int?) =
    if (kind in partKinds) possibleCores(parent.orEmpty()).map { "p:$number:$it" }
    else possibleCores(title).map { "t:$it" }

// Match ignoreCase in compare, including letters with two lowercase forms.
private fun codeKey(name: String, value: String) = buildString {
    append("$name:")
    for (c in value) if (c.isLetterOrDigit()) append(c.uppercaseChar().lowercaseChar())
}

/** Two items that [compare] is sure of always share one. */
internal fun candidateKeys(item: Item) =
    codes(item.codes).map { (name, value) -> codeKey(name, value) } +
        titleKeys(item.kind, item.title, item.parent?.title, item.number)

private fun isBase64Url(text: String): Boolean = text.all { ch ->
    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_'
}

private fun startsWithJsonObject(bytes: ByteArray): Boolean {
    for (b in bytes) {
        when (b.toInt()) {
            ' '.code,
            '\t'.code,
            '\n'.code,
            '\r'.code -> continue
            else -> return b == '{'.code.toByte()
        }
    }
    return false
}

internal fun safeFileName(title: String): String {
    val cleaned =
        cleanText(title)
            .map { ch -> if (ch in "/\\:*?\"<>|") ' ' else ch }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim { it.isWhitespace() || it == '.' }
    val trimmed = truncateUtf8(cleaned, MAX_STEM_UTF8_BYTES).trim { it.isWhitespace() || it == '.' }
    val stem = trimmed.ifBlank { "vehicoule" }
    return "$stem$FILE_EXTENSION"
}

private fun truncateUtf8(text: String, maxBytes: Int): String {
    if (text.encodeToByteArray().size <= maxBytes) return text
    val out = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val end = if (ch.isHighSurrogate() && i + 1 < text.length) i + 2 else i + 1
        val piece = text.substring(i, end)
        val size = piece.encodeToByteArray().size
        if (bytes + size > maxBytes) break
        out.append(piece)
        bytes += size
        i = end
    }
    return out.toString()
}
