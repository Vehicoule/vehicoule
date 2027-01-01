package org.vehicoule.engine.backup

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
internal const val MAX_FUTURE_SKEW_MS = 24L * 3_600_000L
internal const val MAX_BACKUP_LIST = 500_000
internal const val MAX_BACKUP_SMALL_LIST = 1_000

internal fun latestAllowed(now: Long): Long {
    val base = now.coerceAtLeast(0L)
    return if (base > Long.MAX_VALUE - MAX_FUTURE_SKEW_MS) Long.MAX_VALUE
    else base + MAX_FUTURE_SKEW_MS
}

@Serializable
internal class BackupSnapshot(
    val format: JsonElement,
    val madeAtMs: Long,
    @Serializable(with = BoundedItems::class) val items: List<BackupItem>,
    @Serializable(with = BoundedMarks::class) val marks: List<BackupMark> = emptyList(),
    @Serializable(with = BoundedProgress::class) val progress: List<BackupProgress> = emptyList(),
    @Serializable(with = BoundedPlays::class) val plays: List<BackupPlay> = emptyList(),
    @Serializable(with = BoundedLists::class) val lists: List<BackupList> = emptyList(),
    @Serializable(with = BoundedPins::class) val pins: List<BackupPin> = emptyList(),
    @Serializable(with = BoundedRefused::class) val refused: List<BackupRefused> = emptyList(),
    @Serializable(with = BoundedMerged::class) val merged: List<BackupMerged> = emptyList(),
    @Serializable(with = BoundedPlugins::class) val plugins: List<BackupPluginEntry> = emptyList(),
    @Serializable(with = BoundedCatalogues::class) val catalogues: List<String> = emptyList(),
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
    @Serializable(with = BoundedEntries::class) val entries: List<BackupEntry> = emptyList(),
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

private open class BoundedListSerializer<T>(
    private val element: KSerializer<T>,
    private val max: Int,
) : KSerializer<List<T>> {
    private val delegate = ListSerializer(element)
    override val descriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: List<T>) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<T> {
        val composite = decoder.beginStructure(descriptor)
        val result = ArrayList<T>()
        while (true) {
            val index = composite.decodeElementIndex(descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            require(result.size < max)
            result.add(composite.decodeSerializableElement(descriptor, index, element))
        }
        composite.endStructure(descriptor)
        return result
    }
}

private object BoundedItems :
    BoundedListSerializer<BackupItem>(BackupItem.serializer(), MAX_BACKUP_LIST)

private object BoundedMarks :
    BoundedListSerializer<BackupMark>(BackupMark.serializer(), MAX_BACKUP_LIST)

private object BoundedProgress :
    BoundedListSerializer<BackupProgress>(BackupProgress.serializer(), MAX_BACKUP_LIST)

private object BoundedPlays :
    BoundedListSerializer<BackupPlay>(BackupPlay.serializer(), MAX_BACKUP_LIST)

private object BoundedLists :
    BoundedListSerializer<BackupList>(BackupList.serializer(), MAX_BACKUP_LIST)

private object BoundedEntries :
    BoundedListSerializer<BackupEntry>(BackupEntry.serializer(), MAX_BACKUP_LIST)

private object BoundedPins :
    BoundedListSerializer<BackupPin>(BackupPin.serializer(), MAX_BACKUP_LIST)

private object BoundedRefused :
    BoundedListSerializer<BackupRefused>(BackupRefused.serializer(), MAX_BACKUP_LIST)

private object BoundedMerged :
    BoundedListSerializer<BackupMerged>(BackupMerged.serializer(), MAX_BACKUP_LIST)

private object BoundedPlugins :
    BoundedListSerializer<BackupPluginEntry>(BackupPluginEntry.serializer(), MAX_BACKUP_SMALL_LIST)

private object BoundedCatalogues :
    BoundedListSerializer<String>(String.serializer(), MAX_BACKUP_SMALL_LIST)

// Signed queries, fragments and user information must not travel with a backup.
internal fun publicAddress(url: String) =
    '?' !in url && '#' !in url && parseHttpsUrl(url.replace(" ", "%20")) != null

internal fun validId(id: String) = id.length in 1..MAX_ID && cleanText(id) == id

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
                item.parent?.id?.value?.let { put("parentId", it) }
                if (item.creators.any { it.person != null }) {
                    put(
                        "creatorIds",
                        JsonArray(
                            item.creators.map {
                                it.person?.value?.let(::JsonPrimitive) ?: JsonNull
                            },
                        ),
                    )
                }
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
        val base = requireNotNull(parseDescription(obj, ItemId(id)))
        val parent =
            obj["parentId"]?.let { el ->
                val pid = requireNotNull(el.asJsonString())
                requireNotNull(base.parent).copy(id = ItemId(pid))
            } ?: base.parent
        val creators =
            obj["creatorIds"]?.let { el ->
                val arr = el as? JsonArray ?: error("bad creatorIds")
                require(arr.size == base.creators.size)
                base.creators.mapIndexed { index, creator ->
                    val entry = arr[index]
                    val pid = if (entry is JsonNull) null else requireNotNull(entry.asJsonString())
                    creator.copy(person = pid?.let(::ItemId))
                }
            } ?: base.creators
        fun address(name: String) =
            obj[name]?.let { requireNotNull(it.asJsonString()?.takeIf(::publicAddress)) }
        val cover = address("cover")?.let { Cover(it, address("coverSmall")) }
        val sources =
            obj["sources"]
                ?.let { el ->
                    val arr = el as? JsonArray ?: error("bad sources")
                    require(arr.size <= MAX_BACKUP_SMALL_LIST)
                    exchangeJson.decodeFromJsonElement<List<BackupSource>>(arr)
                }
                .orEmpty()
        return BackupItem(base.copy(parent = parent, creators = creators, cover = cover), sources)
    }
}

internal fun parseBackup(bytes: ByteArray, now: Long): BackupSnapshot? =
    try {
        gunzip(bytes, MAX_BACKUP_BYTES)?.also { it.validate(now) }
    } catch (_: Exception) {
        null
    }

private fun BackupSnapshot.validate(now: Long) {
    val latest = latestAllowed(now)
    require(format.asExactLong() == 1L && madeAtMs in 0..latest)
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
    for (entry in items) {
        val item = entry.item
        item.parent?.id?.value?.let { pid -> require(pid in ids && pid != item.id.value) }
        for (creator in item.creators) {
            creator.person?.value?.let { pid -> require(pid in ids && pid != item.id.value) }
        }
    }
    val aliases = hashSetOf<String>()
    for (m in merged) {
        // A joined ID always points straight to a live item. No chains or cycles.
        require(validId(m.oldId) && m.oldId !in ids && aliases.add(m.oldId) && m.newId in ids)
    }
    for (m in marks) {
        val dates = listOfNotNull(m.savedAtMs, m.likedAtMs, m.finishedAtMs)
        require(m.itemId in ids && dates.isNotEmpty() && dates.all { it in 0..latest })
    }
    for (p in progress) {
        require(p.itemId in ids && p.fraction in 0.0..1.0 && p.updatedAtMs in 0..latest)
        require(p.positionMs == null || p.positionMs in 0..MAX_DURATION_MS)
        require(p.place == null || validId(p.place))
    }
    for (p in plays) require(
        p.itemId in ids && p.startedAtMs in 0..latest && p.playedMs in 0..MAX_DURATION_MS,
    )
    val listsSeen = hashSetOf<String>()
    val entries = hashSetOf<String>()
    for (list in lists) {
        require(
            validId(list.id) && listsSeen.add(list.id) && universeFromCode(list.universe) != null,
        )
        // A download or a page says only the ID.
        require(list.id !in ids && list.id !in aliases)
        require(
            cleanText(list.title).isNotEmpty() &&
                list.createdAtMs in 0..latest &&
                list.updatedAtMs in 0..latest,
        )
        for (e in list.entries) {
            require(
                validId(e.id) &&
                    entries.add(e.id) &&
                    e.addedAtMs in 0..latest &&
                    ids[e.itemId] == list.universe,
            )
        }
    }
    for (p in pins) {
        require((p.itemId == null) != (p.listId == null))
        require(if (p.itemId != null) p.itemId in ids else p.listId in listsSeen)
    }
    for (r in refused) require(r.itemId in ids && validId(r.pluginId) && r.checkedAtMs in 0..latest)
    for (p in plugins) {
        require(validId(p.id) && cleanText(p.name).isNotEmpty() && p.order >= 0)
        require(p.catalogue == null || publicAddress(p.catalogue))
    }
    require(catalogues.all(::publicAddress))
}
