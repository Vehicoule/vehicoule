package org.vehicoule.engine.online

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.Plugin

/**
 * What a list was made of, to ask for the rest: it is all inside [Next], so nothing has to be
 * remembered here.
 */
@Serializable
internal data class Ask(
    val what: What,
    val universe: Universe,
    val rest: List<Rest> = emptyList(),
    /** What was searched. */
    val text: String = "",
    val kinds: Set<Kind> = emptySet(),
    /** Of the item or the category, in its plugin. */
    val id: String = "",
) {
    enum class What {
        SEARCH,
        HOME,
        EXPLORE,
        INSIDE,
        CONTENT,
        RADIO,
    }

    /** One plugin that has more, and what it wants to hear again. */
    @Serializable
    data class Rest(val plugin: String, val next: String, val generation: String?) {
        constructor(plugin: Plugin, next: Next) : this(plugin.id, next.value, plugin.generation)

        fun belongsTo(current: Plugin) = plugin == current.id && generation == current.generation
    }

    /** Null when nobody has more. */
    fun next(rest: List<Rest>): Next? =
        if (rest.isEmpty()) null else Next(Json.encodeToString(serializer(), copy(rest = rest)))

    /** With one plugin. */
    fun next(plugin: Plugin, next: Next?): Next? =
        next(listOfNotNull(next?.let { Rest(plugin, it) }))

    companion object {
        private const val MaxLength = 4_000_000

        /** Null when it is damaged. */
        fun read(next: Next): Ask? =
            if (next.value.length > MaxLength) null
            else
                runCatching { Json.decodeFromString(serializer(), next.value) }
                    .getOrNull()
                    ?.takeIf {
                        it.rest.isNotEmpty() &&
                            it.rest.all { part -> part.next.length in 1..50_000 } &&
                            it.rest.distinctBy { part -> part.plugin }.size == it.rest.size &&
                            (it.what != What.INSIDE || it.rest.size == 1) &&
                            it.id.length <= 1_000
                    }
    }
}
