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

/** The file on the device, else the plugins that have the item, in the user's order. */
internal class SourceOpener(
    private val database: Database,
    private val files: Opener,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val http: Http,
) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val file = files.open(item, fresh)
        if (file is Answer.Ok) return file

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
            when (val answer = runner.open(plugin, id, item.kind)) {
                is Answer.Failed -> problem = answer.problem
                is Answer.Ok -> {
                    val best = bestAudio(answer.value) ?: continue
                    return Answer.Ok(
                        Playable(
                            Media(
                                best.url,
                                best.headers,
                                best.mime,
                                GuardedHttp(http, plugin.hosts),
                            ),
                            answer.value.expiresAtMs,
                        ),
                    )
                }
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
