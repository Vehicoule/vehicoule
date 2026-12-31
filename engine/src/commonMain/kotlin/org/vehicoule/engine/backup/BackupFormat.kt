package org.vehicoule.engine.backup

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.vehicoule.api.BackupPlugin
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.engine.gunzip
import org.vehicoule.engine.plugins.asJsonString
import org.vehicoule.engine.plugins.cleanText
import org.vehicoule.engine.plugins.parseHttpsUrl
import org.vehicoule.engine.sharing.MAX_DURATION_MS
import org.vehicoule.engine.sharing.MAX_ID
import org.vehicoule.engine.sharing.asExactLong
import org.vehicoule.engine.sharing.describe
import org.vehicoule.engine.sharing.exchangeJson
import org.vehicoule.engine.sharing.parseDescription
import org.vehicoule.engine.sharing.universeCode
import org.vehicoule.engine.sharing.universeFromCode

internal const val MAX_BACKUP_BYTES = 200 shl 20

@Serializable
internal class BackupSnapshot(
    val format: JsonElement,
    val madeAtMs: Long,
    val items: List<BackupItem>,
    val marks: List<BackupMark> = emptyList(),
    val progress: List<BackupProgress> = emptyList(),
    val plays: List<BackupPlay> = emptyList(),
    val lists: List<BackupList> = emptyList(),
    val pins: List<BackupPin> = emptyList(),
    val refused: List<BackupRefused> = emptyList(),
    val merged: List<BackupMerged> = emptyList(),
    val plugins: List<BackupPluginEntry> = emptyList(),
    val catalogues: List<String> = emptyList(),
) {
    fun toSummary() =
        BackupSummary(
            madeAtMs,
            items.size,
            lists.size,
            plugins.map { BackupPlugin(it.id, cleanText(it.name), it.catalogue) },
            catalogues,
        )
}

@Serializable(with = BackupItemSerializer::class)
internal class BackupItem(val item: Item, val sources: List<BackupSource>)

@Serializable
internal class BackupSource(
    @SerialName("plugin") val pluginId: String,
    @SerialName("id") val externalId: String,
    @SerialName("by") val decidedBy: String,
) {
    val key
        get() = pluginId to externalId
}

@Serializable
internal class BackupMark(
    @SerialName("item") val itemId: String,
    val savedAtMs: Long?,
    val likedAtMs: Long?,
    val finishedAtMs: Long?,
)

@Serializable
internal class BackupProgress(
    @SerialName("item") val itemId: String,
    val positionMs: Long?,
    val place: String?,
    val fraction: Double,
    val updatedAtMs: Long,
)

@Serializable
internal class BackupPlay(
    @SerialName("item") val itemId: String,
    val startedAtMs: Long,
    val playedMs: Long,
)

@Serializable
internal class BackupList(
    val id: String,
    val universe: String,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val entries: List<BackupEntry> = emptyList(),
)

@Serializable
internal class BackupEntry(
    val id: String,
    @SerialName("item") val itemId: String,
    val addedAtMs: Long,
)

/** One of the two. */
@Serializable
internal class BackupPin(
    @SerialName("item") val itemId: String? = null,
    @SerialName("list") val listId: String? = null,
)

@Serializable
internal class BackupRefused(
    @SerialName("item") val itemId: String,
    @SerialName("plugin") val pluginId: String,
    val checkedAtMs: Long,
)

@Serializable
internal class BackupMerged(
    @SerialName("old") val oldId: String,
    @SerialName("new") val newId: String,
)

@Serializable
internal class BackupPluginEntry(
    val id: String,
    val name: String,
    val catalogue: String?,
    val order: Int = 0,
    val enabled: Boolean = true,
)

// Signed queries, fragments and user information must not travel with a backup.
internal fun publicAddress(url: String) =
    '?' !in url && '#' !in url && parseHttpsUrl(url.replace(" ", "%20")) != null

private fun validId(id: String) = id.length in 1..MAX_ID && cleanText(id) == id

internal fun portableSource(id: String) =
    !id.startsWith('/') &&
        !id.startsWith("file:", true) &&
        !id.startsWith("content:", true) &&
        '\\' !in id &&
        ("://" !in id || publicAddress(id))

// Only one description at a time becomes a JSON tree, even for a whole library.
internal object BackupItemSerializer : KSerializer<BackupItem> {
    override val descriptor = JsonObject.serializer().descriptor

    override fun serialize(encoder: Encoder, value: BackupItem) {
        val item = value.item
        (encoder as JsonEncoder).encodeJsonElement(
            buildJsonObject {
                put("id", item.id.value)
                describe(item)
                item.cover
                    ?.takeIf { publicAddress(it.large) }
                    ?.let { cover ->
                        put("cover", cover.large)
                        cover.small?.takeIf(::publicAddress)?.let { put("coverSmall", it) }
                    }
                if (value.sources.isNotEmpty())
                    put("sources", exchangeJson.encodeToJsonElement(value.sources))
            },
        )
    }

    override fun deserialize(decoder: Decoder): BackupItem {
        val obj = (decoder as JsonDecoder).decodeJsonElement().jsonObject
        val id = requireNotNull(obj["id"].asJsonString())
        val item = requireNotNull(parseDescription(obj, ItemId(id)))
        fun address(name: String) =
            obj[name]?.let { requireNotNull(it.asJsonString()?.takeIf(::publicAddress)) }
        val cover = address("cover")?.let { Cover(it, address("coverSmall")) }
        val sources =
            obj["sources"]
                ?.let { exchangeJson.decodeFromJsonElement<List<BackupSource>>(it) }
                .orEmpty()
        return BackupItem(item.copy(cover = cover), sources)
    }
}

internal fun parseBackup(bytes: ByteArray, now: Long): BackupSnapshot? =
    try {
        gunzip(bytes, MAX_BACKUP_BYTES)?.also { it.validate(now) }
    } catch (_: Exception) {
        null
    }

private fun BackupSnapshot.validate(now: Long) {
    require(format.asExactLong() == 1L && madeAtMs in 0..now)
    val ids = HashMap<String, String>(items.size)
    for (entry in items) {
        val item = entry.item
        val sources = entry.sources
        val id = item.id.value
        require(validId(id) && ids.put(id, universeCode(item.universe)) == null)
        require(sources.distinctBy { it.key }.size == sources.size)
        for (s in sources) {
            require(validId(s.pluginId) && validId(s.externalId) && portableSource(s.externalId))
            require(s.decidedBy == "origin" || s.decidedBy == "match" || s.decidedBy == "user")
        }
    }
    val aliases = hashSetOf<String>()
    for (m in merged) {
        // A joined ID always points straight to a live item. No chains or cycles.
        require(validId(m.oldId) && m.oldId !in ids && aliases.add(m.oldId) && m.newId in ids)
    }
    for (m in marks) {
        val dates = listOfNotNull(m.savedAtMs, m.likedAtMs, m.finishedAtMs)
        require(m.itemId in ids && dates.isNotEmpty() && dates.all { it in 0..now })
    }
    for (p in progress) {
        require(p.itemId in ids && p.fraction in 0.0..1.0 && p.updatedAtMs in 0..now)
        require(p.positionMs == null || p.positionMs in 0..MAX_DURATION_MS)
        require(p.place == null || validId(p.place))
    }
    for (p in plays) require(
        p.itemId in ids && p.startedAtMs in 0..now && p.playedMs in 0..MAX_DURATION_MS,
    )
    val listsSeen = hashSetOf<String>()
    val entries = hashSetOf<String>()
    for (list in lists) {
        require(
            validId(list.id) && listsSeen.add(list.id) && universeFromCode(list.universe) != null,
        )
        require(
            cleanText(list.title).isNotEmpty() &&
                list.createdAtMs in 0..now &&
                list.updatedAtMs in 0..now,
        )
        for (e in list.entries) {
            require(
                validId(e.id) &&
                    entries.add(e.id) &&
                    e.addedAtMs in 0..now &&
                    ids[e.itemId] == list.universe,
            )
        }
    }
    for (p in pins) {
        require((p.itemId == null) != (p.listId == null))
        require(if (p.itemId != null) p.itemId in ids else p.listId in listsSeen)
    }
    for (r in refused) require(r.itemId in ids && validId(r.pluginId) && r.checkedAtMs in 0..now)
    for (p in plugins) {
        require(validId(p.id) && cleanText(p.name).isNotEmpty() && p.order >= 0)
        require(p.catalogue == null || publicAddress(p.catalogue))
    }
    require(catalogues.all(::publicAddress))
}
