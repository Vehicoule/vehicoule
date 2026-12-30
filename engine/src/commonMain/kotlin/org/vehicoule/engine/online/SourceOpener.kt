package org.vehicoule.engine.online

import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Http
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.known
import org.vehicoule.engine.plugins.GuardedHttp
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Opened
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.Role

/** The file on the device, else the plugins. */
internal class SourceOpener(
    private val files: Opener,
    private val plugins: PluginOpener,
) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val file = files.open(item, fresh)
        if (file is Answer.Ok) return file
        return when (val answer = plugins.open(item) { bestAudio(it) != null }) {
            is Answer.Failed -> answer
            is Answer.Ok -> {
                val (opened, http) = answer.value
                val best = checkNotNull(bestAudio(opened))
                Answer.Ok(
                    Playable(Media(best.url, best.headers, best.mime, http), opened.expiresAtMs),
                )
            }
        }
    }
}

/** What a plugin gave. Its files are only read through [http], which knows its hosts. */
internal data class OpenedBy(val opened: Opened, val http: Http)

/** Playing and downloading both start here. */
internal class PluginOpener(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val http: Http,
) {
    /** The first that has the item and gives something [usable], in the user's order. */
    suspend fun open(
        item: Item,
        background: Boolean = false,
        usable: (Opened) -> Boolean,
    ): Answer<OpenedBy> {
        val sources =
            database
                .use {
                    known(item)?.let { sourceQueries.of(it.value).executeAsList() }.orEmpty()
                }
                .associate { it.plugin_id to it.external_id } +
                listOfNotNull(item.source).associate { it.plugin to it.id }
        var problem = if (sources.isEmpty()) Problem.NOT_FOUND else Problem.UNAVAILABLE
        for (plugin in plugins.able(item.universe, Ability.OPEN)) {
            val id = sources[plugin.id] ?: continue
            when (val answer = runner.open(plugin, id, item.kind, background)) {
                is Answer.Failed -> problem = answer.problem
                is Answer.Ok ->
                    if (usable(answer.value))
                        return Answer.Ok(OpenedBy(answer.value, GuardedHttp(http, plugin.hosts)))
            }
        }
        return Answer.Failed(problem)
    }
}

/** Sound alone before sound with a picture, then the most bits. */
internal fun bestAudio(opened: Opened): OpenedFile? =
    opened.files
        .filter { it.role == Role.AUDIO || it.role == Role.MEDIA }
        .maxWithOrNull(compareBy({ it.mime.startsWith("audio/") }, { it.bitrate ?: 0 }))
