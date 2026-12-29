package org.vehicoule.engine.plugins

import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.Limits

/** [language] and [region] as in `fr` and `FR`. */
internal data class Locale(val language: String, val region: String)

/** One plugin as it is run: its code, and the hosts the user accepted. */
internal class Plugin(val id: String, val code: String, val hosts: List<String>)

internal data class SearchQuery(
    val text: String,
    val kinds: Set<Kind> = emptySet(),
    /** Set when we look for an item we already know. */
    val like: Item? = null,
    val next: Next? = null,
)

/** Where [PluginRunner.browse] looks. */
internal sealed interface At {
    data object Home : At

    data object Explore : At

    data class Inside(val id: String) : At
}

internal data class Opened(
    val files: List<OpenedFile>,
    val expiresAtMs: Long? = null,
    /** `rtl` or `vertical`. Left to right when null. */
    val reading: String? = null,
    val skip: List<Skip> = emptyList(),
)

internal data class OpenedFile(
    val url: String,
    val mime: String,
    val role: Role,
    val headers: Map<String, String> = emptyMap(),
    val bytes: Long? = null,
    val bitrate: Int? = null,
    val codec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val language: String? = null,
    val label: String? = null,
)

internal enum class Role {
    MEDIA,
    VIDEO,
    AUDIO,
    SUBTITLE,
    DOCUMENT,
    PAGE,
}

internal data class Skip(val part: String, val fromMs: Long, val toMs: Long)

/** Lyrics that could belong to a track. The engine decides. */
internal data class FoundLyrics(
    val title: String,
    val creators: List<String>,
    val album: String? = null,
    val durationMs: Long? = null,
    val synced: String? = null,
    val plain: String? = null,
    val instrumental: Boolean = false,
)

/**
 * Asks one plugin one thing. Each call has its own JavaScript engine, so nothing stays from one to
 * the next. Answers are checked and turned into our types; items get their [Source] and their ID.
 *
 * Calls made in the [background] wait while others are there.
 */
internal class PluginRunner(
    private val http: Http,
    private val locale: () -> Locale,
    private val limits: Limits = Limits(),
) {
    /** What the plugin says about itself, as JSON. Null when it does not start. */
    suspend fun manifest(code: String): String? = TODO()

    suspend fun search(
        plugin: Plugin,
        query: SearchQuery,
        background: Boolean = false,
    ): Answer<ItemList> = TODO()

    suspend fun browse(
        plugin: Plugin,
        at: At,
        universe: Universe,
        next: Next? = null,
        background: Boolean = false,
    ): Answer<Page> = TODO()

    /** With [next], only the rest of the content: the item is then the one that was asked. */
    suspend fun details(
        plugin: Plugin,
        item: Item,
        next: Next? = null,
        background: Boolean = false,
    ): Answer<Details> = TODO()

    suspend fun radio(
        plugin: Plugin,
        id: String,
        kind: Kind,
        next: Next? = null,
        background: Boolean = false,
    ): Answer<ItemList> = TODO()

    suspend fun open(
        plugin: Plugin,
        id: String,
        kind: Kind,
        background: Boolean = false,
    ): Answer<Opened> = TODO()

    suspend fun lyrics(
        plugin: Plugin,
        track: Item,
        background: Boolean = false,
    ): Answer<List<FoundLyrics>> = TODO()

    /** The last lines plugins wrote, oldest first. For the diagnostics. */
    val log: List<String>
        get() = TODO()
}
