package org.vehicoule.engine.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.vehicoule.api.Answer
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.api.Section
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.codes
import org.vehicoule.engine.downloads.coverName
import org.vehicoule.engine.fold
import org.vehicoule.engine.plugins.GuardedHttp
import org.vehicoule.engine.plugins.downloadBytes
import org.vehicoule.engine.plugins.hostOfHttpsUrl

private const val MAX_COVER = 5 * 1024 * 1024

/**
 * Pictures from the files of the user ([kept]), then those that came with a song ([downloads]),
 * then the network. An address was checked when it was received; what it sends to must be a host of
 * a plugin in use ([hosts]).
 */
internal class Covers(
    private val kept: OwnFiles?,
    private val downloads: OwnFiles,
    private val http: Http,
    private val hosts: suspend () -> List<String>,
) {
    suspend fun read(address: String): Answer<ByteArray> {
        val notFound = Answer.Failed(Problem.NOT_FOUND)
        if (address.startsWith("cover:")) {
            val name = address.removePrefix("cover:")
            if (!name.all { it in '0'..'9' || it in 'a'..'z' || it == '-' }) return notFound
            return kept?.read("$name.jpg")?.let { Answer.Ok(it) } ?: notFound
        }
        val host = hostOfHttpsUrl(address) ?: return notFound
        downloads.read(coverName(address))?.let {
            return Answer.Ok(it)
        }
        return downloadBytes(GuardedHttp(http, hosts() + host), address, MAX_COVER, false)
    }
}

internal fun letter(title: String): String =
    fold(title).firstOrNull()?.takeIf(Char::isLetter)?.uppercase() ?: "#"

@Serializable
private class ItemText(
    val v: Int,
    val id: String,
    val universe: Universe,
    val kind: Kind,
    val title: String,
    val section: Section? = null,
    val creators: List<Named> = emptyList(),
    val durationMs: Long? = null,
    val year: Int? = null,
    val cover: String? = null,
    val coverSmall: String? = null,
    val codes: Map<String, String> = emptyMap(),
    val parent: Named? = null,
    val number: Int? = null,
    val group: Int? = null,
    val count: Int? = null,
    val explicit: Boolean? = null,
    val plugin: String? = null,
    val pluginId: String? = null,
)

@Serializable
private class Named(
    val name: String,
    val id: String? = null,
    val plugin: String? = null,
    val pluginId: String? = null,
)

private const val VERSION = 1

private fun source(plugin: String?, id: String?) =
    if (plugin == null || id == null) null else Source(plugin, id)

internal fun textOf(item: Item): String =
    Json.encodeToString(
        ItemText(
            VERSION,
            item.id.value,
            item.universe,
            item.kind,
            item.title,
            item.section,
            item.creators.map {
                Named(it.name, it.person?.value, it.source?.plugin, it.source?.id)
            },
            item.durationMs,
            item.year,
            item.cover?.large,
            item.cover?.small,
            codes(item.codes),
            item.parent?.let { Named(it.title, it.id?.value, it.source?.plugin, it.source?.id) },
            item.number,
            item.group,
            item.count,
            item.explicit,
            item.source?.plugin,
            item.source?.id,
        ),
    )

internal fun itemFrom(text: String): Item? {
    val read = runCatching { Json.decodeFromString<ItemText>(text) }.getOrNull() ?: return null
    if (read.v != VERSION) return null
    return Item(
        ItemId(read.id),
        read.universe,
        read.kind,
        read.title,
        read.section,
        read.creators.map {
            Creator(it.name, it.id?.let(::ItemId), source(it.plugin, it.pluginId))
        },
        read.durationMs,
        read.year,
        read.cover?.let { Cover(it, read.coverSmall) },
        if (read.codes.isEmpty()) Codes() else codes(read.codes),
        read.parent?.let { Parent(it.name, it.id?.let(::ItemId), source(it.plugin, it.pluginId)) },
        read.number,
        read.group,
        read.count,
        read.explicit,
        source(read.plugin, read.pluginId),
    )
}
