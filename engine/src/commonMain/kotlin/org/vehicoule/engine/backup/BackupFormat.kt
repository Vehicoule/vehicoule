package org.vehicoule.engine.backup

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.vehicoule.api.BackupPlugin
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.gunzip
import org.vehicoule.engine.plugins.asJsonString
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.sharing.MAX_DURATION_MS
import org.vehicoule.engine.sharing.MAX_ID
import org.vehicoule.engine.sharing.appendDescriptionFields
import org.vehicoule.engine.sharing.appendJsonString
import org.vehicoule.engine.sharing.asExactBoolean
import org.vehicoule.engine.sharing.asExactInt
import org.vehicoule.engine.sharing.asExactLong
import org.vehicoule.engine.sharing.asFiniteDouble
import org.vehicoule.engine.sharing.asValidId
import org.vehicoule.engine.sharing.isValidHttpsUrl
import org.vehicoule.engine.sharing.parseDescription
import org.vehicoule.engine.sharing.parseJsonObjectSafely
import org.vehicoule.engine.sharing.universeCode
import org.vehicoule.engine.sharing.universeFromCode

internal const val BACKUP_FORMAT_VERSION = 1L
internal const val MAX_BACKUP_BYTES = 200 shl 20
private val VALID_DECIDED_BY = setOf("origin", "match", "user")

internal data class BackupSnapshot(
    val madeAtMs: Long,
    val items: List<BackupItem>,
    val marks: List<BackupMark>,
    val progress: List<BackupProgress>,
    val plays: List<BackupPlay>,
    val lists: List<BackupList>,
    val refused: List<BackupRefused>,
    val merged: List<BackupMerged>,
    val plugins: List<BackupPluginEntry>,
    val catalogues: List<String>,
) {
    fun toSummary(): BackupSummary =
        BackupSummary(
            madeAtMs = madeAtMs,
            items = items.size,
            lists = lists.size,
            plugins = plugins.map { BackupPlugin(it.id, it.name, it.catalogue) },
            catalogues = catalogues,
        )
}

internal data class BackupItem(val item: Item, val sources: List<BackupSource>)

internal data class BackupSource(
    val pluginId: String,
    val externalId: String,
    val decidedBy: String,
)

internal data class BackupMark(
    val itemId: String,
    val savedAtMs: Long?,
    val likedAtMs: Long?,
    val finishedAtMs: Long?,
)

internal data class BackupProgress(
    val itemId: String,
    val positionMs: Long?,
    val place: String?,
    val fraction: Double,
    val updatedAtMs: Long,
)

internal data class BackupPlay(val itemId: String, val startedAtMs: Long, val playedMs: Long)

internal data class BackupList(
    val id: String,
    val universe: Universe,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val entries: List<BackupEntry>,
)

internal data class BackupEntry(val id: String, val itemId: String, val addedAtMs: Long)

internal data class BackupRefused(val itemId: String, val pluginId: String, val checkedAtMs: Long)

internal data class BackupMerged(val oldId: String, val newId: String)

internal data class BackupPluginEntry(
    val id: String,
    val name: String,
    val catalogue: String?,
    val order: Int,
    val enabled: Boolean,
)

internal fun encodeBackupJson(snapshot: BackupSnapshot): String = buildString {
    append("{\"format\":")
    append(BACKUP_FORMAT_VERSION)
    append(",\"madeAtMs\":")
    append(snapshot.madeAtMs)
    append(",\"items\":[")
    snapshot.items.forEachIndexed { index, entry ->
        if (index > 0) append(',')
        appendBackupItem(entry)
    }
    append("],\"marks\":[")
    snapshot.marks.forEachIndexed { index, mark ->
        if (index > 0) append(',')
        append("{\"item\":")
        appendJsonString(mark.itemId)
        mark.savedAtMs?.let {
            append(",\"savedAtMs\":")
            append(it)
        }
        mark.likedAtMs?.let {
            append(",\"likedAtMs\":")
            append(it)
        }
        mark.finishedAtMs?.let {
            append(",\"finishedAtMs\":")
            append(it)
        }
        append('}')
    }
    append("],\"progress\":[")
    snapshot.progress.forEachIndexed { index, p ->
        if (index > 0) append(',')
        append("{\"item\":")
        appendJsonString(p.itemId)
        p.positionMs?.let {
            append(",\"positionMs\":")
            append(it)
        }
        p.place?.let {
            append(",\"place\":")
            appendJsonString(it)
        }
        append(",\"fraction\":")
        append(if (p.fraction.isFinite()) p.fraction.coerceIn(0.0, 1.0) else 0.0)
        append(",\"updatedAtMs\":")
        append(p.updatedAtMs)
        append('}')
    }
    append("],\"plays\":[")
    snapshot.plays.forEachIndexed { index, play ->
        if (index > 0) append(',')
        append("{\"item\":")
        appendJsonString(play.itemId)
        append(",\"startedAtMs\":")
        append(play.startedAtMs)
        append(",\"playedMs\":")
        append(play.playedMs)
        append('}')
    }
    append("],\"lists\":[")
    snapshot.lists.forEachIndexed { index, list ->
        if (index > 0) append(',')
        append("{\"id\":")
        appendJsonString(list.id)
        append(",\"universe\":")
        appendJsonString(universeCode(list.universe))
        append(",\"title\":")
        appendJsonString(list.title)
        append(",\"createdAtMs\":")
        append(list.createdAtMs)
        append(",\"updatedAtMs\":")
        append(list.updatedAtMs)
        append(",\"entries\":[")
        list.entries.forEachIndexed { entryIndex, e ->
            if (entryIndex > 0) append(',')
            append("{\"id\":")
            appendJsonString(e.id)
            append(",\"item\":")
            appendJsonString(e.itemId)
            append(",\"addedAtMs\":")
            append(e.addedAtMs)
            append('}')
        }
        append("]}")
    }
    append("],\"refused\":[")
    snapshot.refused.forEachIndexed { index, r ->
        if (index > 0) append(',')
        append("{\"item\":")
        appendJsonString(r.itemId)
        append(",\"plugin\":")
        appendJsonString(r.pluginId)
        append(",\"checkedAtMs\":")
        append(r.checkedAtMs)
        append('}')
    }
    append("],\"merged\":[")
    snapshot.merged.forEachIndexed { index, m ->
        if (index > 0) append(',')
        append("{\"old\":")
        appendJsonString(m.oldId)
        append(",\"new\":")
        appendJsonString(m.newId)
        append('}')
    }
    append("],\"plugins\":[")
    snapshot.plugins.forEachIndexed { index, plugin ->
        if (index > 0) append(',')
        append("{\"id\":")
        appendJsonString(plugin.id)
        append(",\"name\":")
        appendJsonString(plugin.name)
        plugin.catalogue?.let {
            append(",\"catalogue\":")
            appendJsonString(it)
        }
        append(",\"order\":")
        append(plugin.order)
        append(",\"enabled\":")
        append(plugin.enabled)
        append('}')
    }
    append("],\"catalogues\":[")
    snapshot.catalogues.forEachIndexed { index, url ->
        if (index > 0) append(',')
        appendJsonString(url)
    }
    append("]}")
}

private fun StringBuilder.appendBackupItem(entry: BackupItem) {
    append("{\"id\":")
    appendJsonString(entry.item.id.value)
    append(',')
    appendDescriptionFields(entry.item)
    val cover = entry.item.cover
    if (cover != null && isValidHttpsUrl(cover.large)) {
        append(",\"cover\":")
        appendJsonString(cover.large)
        cover.small?.takeIf(::isValidHttpsUrl)?.let {
            append(",\"coverSmall\":")
            appendJsonString(it)
        }
    }
    if (entry.sources.isNotEmpty()) {
        append(",\"sources\":[")
        entry.sources.forEachIndexed { index, source ->
            if (index > 0) append(',')
            append("{\"plugin\":")
            appendJsonString(source.pluginId)
            append(",\"id\":")
            appendJsonString(source.externalId)
            append(",\"by\":")
            appendJsonString(source.decidedBy)
            append('}')
        }
        append(']')
    }
    append('}')
}

internal fun parseBackup(bytes: ByteArray): BackupSnapshot? {
    if (bytes.isEmpty()) return null
    val raw = gunzip(bytes, MAX_BACKUP_BYTES) ?: return null
    val root = parseJsonObjectSafely(raw) ?: return null
    if (root["format"].asExactLong() != BACKUP_FORMAT_VERSION) return null
    val madeAtMs = root["madeAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
    val itemsArr = root["items"] as? JsonArray ?: return null
    val items = ArrayList<BackupItem>(itemsArr.size)
    val itemIds = HashSet<String>(itemsArr.size)
    for (element in itemsArr) {
        val parsed = parseBackupItem(element) ?: return null
        if (!itemIds.add(parsed.item.id.value)) return null
        items += parsed
    }
    val marks = parseOptionalArray(root["marks"]) { parseBackupMark(it, itemIds) } ?: return null
    val progress =
        parseOptionalArray(root["progress"]) { parseBackupProgress(it, itemIds) } ?: return null
    val plays = parseOptionalArray(root["plays"]) { parseBackupPlay(it, itemIds) } ?: return null
    val lists = parseBackupLists(root["lists"], itemIds) ?: return null
    val refused =
        parseOptionalArray(root["refused"]) { parseBackupRefused(it, itemIds) } ?: return null
    val merged =
        parseOptionalArray(root["merged"]) { parseBackupMerged(it, itemIds) } ?: return null
    val plugins = parseOptionalArray(root["plugins"], ::parseBackupPlugin) ?: return null
    val catalogues = parseOptionalArray(root["catalogues"], ::parseHttpsUrl) ?: return null
    return BackupSnapshot(
        madeAtMs = madeAtMs,
        items = items,
        marks = marks,
        progress = progress,
        plays = plays,
        lists = lists,
        refused = refused,
        merged = merged,
        plugins = plugins,
        catalogues = catalogues,
    )
}

private inline fun <T> parseOptionalArray(
    element: JsonElement?,
    parse: (JsonElement) -> T?,
): List<T>? {
    if (element == null) return emptyList()
    val arr = element as? JsonArray ?: return null
    val out = ArrayList<T>(arr.size)
    for (entry in arr) out += parse(entry) ?: return null
    return out
}

private fun parseBackupItem(element: JsonElement): BackupItem? {
    val obj = element as? JsonObject ?: return null
    val id = obj["id"].asValidId() ?: return null
    val base = parseDescription(obj, ItemId(id)) ?: return null
    val coverLarge = parseOptionalHttpsUrl(obj["cover"]) ?: return null
    val coverSmall = parseOptionalHttpsUrl(obj["coverSmall"]) ?: return null
    val cover = coverLarge.value?.let { Cover(it, coverSmall.value) }
    val sources = parseOptionalArray(obj["sources"], ::parseBackupSource) ?: return null
    return BackupItem(base.copy(cover = cover), sources)
}

private fun parseBackupSource(element: JsonElement): BackupSource? {
    val obj = element as? JsonObject ?: return null
    val pluginId = obj["plugin"].asValidId() ?: return null
    val externalId = obj["id"].asValidId() ?: return null
    val decidedBy = obj["by"].asJsonString()?.takeIf { it in VALID_DECIDED_BY } ?: return null
    return BackupSource(pluginId, externalId, decidedBy)
}

private fun parseBackupMark(element: JsonElement, itemIds: Set<String>): BackupMark? {
    val obj = element as? JsonObject ?: return null
    val itemId = obj["item"].asValidId()?.takeIf { it in itemIds } ?: return null
    val saved = parseOptionalTimestamp(obj["savedAtMs"]) ?: return null
    val liked = parseOptionalTimestamp(obj["likedAtMs"]) ?: return null
    val finished = parseOptionalTimestamp(obj["finishedAtMs"]) ?: return null
    if (saved.value == null && liked.value == null && finished.value == null) return null
    return BackupMark(itemId, saved.value, liked.value, finished.value)
}

private fun parseBackupProgress(element: JsonElement, itemIds: Set<String>): BackupProgress? {
    val obj = element as? JsonObject ?: return null
    val itemId = obj["item"].asValidId()?.takeIf { it in itemIds } ?: return null
    val position = parseOptionalDuration(obj["positionMs"]) ?: return null
    val place = parseOptionalPlace(obj["place"]) ?: return null
    val fraction = obj["fraction"].asFiniteDouble()?.takeIf { it in 0.0..1.0 } ?: return null
    val updatedAtMs = obj["updatedAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
    return BackupProgress(itemId, position.value, place.value, fraction, updatedAtMs)
}

private fun parseBackupPlay(element: JsonElement, itemIds: Set<String>): BackupPlay? {
    val obj = element as? JsonObject ?: return null
    val itemId = obj["item"].asValidId()?.takeIf { it in itemIds } ?: return null
    val startedAtMs = obj["startedAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
    val playedMs =
        obj["playedMs"].asExactLong()?.takeIf { it in 0L..MAX_DURATION_MS } ?: return null
    return BackupPlay(itemId, startedAtMs, playedMs)
}

private fun parseBackupLists(element: JsonElement?, itemIds: Set<String>): List<BackupList>? {
    if (element == null) return emptyList()
    val arr = element as? JsonArray ?: return null
    val listIds = HashSet<String>(arr.size)
    val entryIds = HashSet<String>()
    val out = ArrayList<BackupList>(arr.size)
    for (entry in arr) {
        val obj = entry as? JsonObject ?: return null
        val id = obj["id"].asValidId() ?: return null
        if (!listIds.add(id)) return null
        val universe = obj["universe"].asJsonString()?.let(::universeFromCode) ?: return null
        val title =
            obj["title"].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty) ?: return null
        val createdAtMs = obj["createdAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
        val updatedAtMs = obj["updatedAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
        val entries =
            parseOptionalArray(obj["entries"]) { rawEntry ->
                val eObj = rawEntry as? JsonObject ?: return@parseOptionalArray null
                val eId = eObj["id"].asValidId() ?: return@parseOptionalArray null
                if (!entryIds.add(eId)) return@parseOptionalArray null
                val itemId =
                    eObj["item"].asValidId()?.takeIf { it in itemIds }
                        ?: return@parseOptionalArray null
                val addedAtMs =
                    eObj["addedAtMs"].asExactLong()?.takeIf { it >= 0L }
                        ?: return@parseOptionalArray null
                BackupEntry(eId, itemId, addedAtMs)
            } ?: return null
        out += BackupList(id, universe, title, createdAtMs, updatedAtMs, entries)
    }
    return out
}

private fun parseBackupRefused(element: JsonElement, itemIds: Set<String>): BackupRefused? {
    val obj = element as? JsonObject ?: return null
    val itemId = obj["item"].asValidId()?.takeIf { it in itemIds } ?: return null
    val pluginId = obj["plugin"].asValidId() ?: return null
    val checkedAtMs = obj["checkedAtMs"].asExactLong()?.takeIf { it >= 0L } ?: return null
    return BackupRefused(itemId, pluginId, checkedAtMs)
}

private fun parseBackupMerged(element: JsonElement, itemIds: Set<String>): BackupMerged? {
    val obj = element as? JsonObject ?: return null
    val oldId = obj["old"].asValidId() ?: return null
    val newId = obj["new"].asValidId()?.takeIf { it in itemIds } ?: return null
    if (oldId == newId) return null
    return BackupMerged(oldId, newId)
}

private fun parseBackupPlugin(element: JsonElement): BackupPluginEntry? {
    val obj = element as? JsonObject ?: return null
    val id = obj["id"].asValidId() ?: return null
    val name =
        obj["name"].asJsonString()?.let(::cleanText)?.takeIf(String::isNotEmpty) ?: return null
    val catalogue = parseOptionalHttpsUrl(obj["catalogue"]) ?: return null
    val order =
        if ("order" in obj) obj["order"].asExactInt()?.takeIf { it >= 0 } ?: return null else 0
    val enabled = if ("enabled" in obj) obj["enabled"].asExactBoolean() ?: return null else true
    return BackupPluginEntry(id, name, catalogue.value, order, enabled)
}

private fun parseHttpsUrl(element: JsonElement): String? =
    element.asJsonString()?.takeIf(::isValidHttpsUrl)

private class Optional<T>(val value: T?)

private fun parseOptionalHttpsUrl(element: JsonElement?): Optional<String>? {
    if (element == null || element is JsonNull) return Optional(null)
    val url = element.asJsonString()?.takeIf(::isValidHttpsUrl) ?: return null
    return Optional(url)
}

private fun parseOptionalTimestamp(element: JsonElement?): Optional<Long>? {
    if (element == null || element is JsonNull) return Optional(null)
    val value = element.asExactLong()?.takeIf { it >= 0L } ?: return null
    return Optional(value)
}

private fun parseOptionalDuration(element: JsonElement?): Optional<Long>? {
    if (element == null || element is JsonNull) return Optional(null)
    val value = element.asExactLong()?.takeIf { it in 0L..MAX_DURATION_MS } ?: return null
    return Optional(value)
}

private fun parseOptionalPlace(element: JsonElement?): Optional<String>? {
    if (element == null || element is JsonNull) return Optional(null)
    val value =
        element.asJsonString()?.let { cleanText(it, MAX_ID) }?.takeIf(String::isNotEmpty)
            ?: return null
    return Optional(value)
}
