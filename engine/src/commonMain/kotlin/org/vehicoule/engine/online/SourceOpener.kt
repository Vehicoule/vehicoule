package org.vehicoule.engine.online

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.plugins.GuardedHttp
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Opened
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Plugin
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
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val finder: Finder,
    private val http: Http,
) {
    /**
     * The first that has the item and gives something [usable], in the user's order. The item is
     * looked for in those that do not know it yet. What is doubtful is never opened. A plugin that
     * goes away meanwhile is passed over; what it opened before keeps working.
     */
    suspend fun open(
        item: Item,
        background: Boolean = false,
        usable: (Opened) -> Boolean,
    ): Answer<OpenedBy> {
        val able = plugins.able(item.universe, Ability.OPEN)
        return finder.first(item, able, background, touched = true) { plugin, id ->
            when (val answer = runner.open(plugin, id, item.kind, background)) {
                is Answer.Failed -> answer
                is Answer.Ok ->
                    if (usable(answer.value))
                        Answer.Ok(OpenedBy(answer.value, GuardedHttp(http, plugin.hosts)))
                    else Answer.Failed(Problem.UNAVAILABLE)
            }
        }
    }
}

/** A change interrupts discovery or opening. An already opened file has its own lifetime. */
internal suspend fun <T> PluginRunner.whileCurrent(plugin: Plugin, block: suspend () -> T): T? =
    coroutineScope {
        if (!current(plugin)) return@coroutineScope null
        val work = async { block() }
        val watch = launch {
            awaitChange(plugin)
            work.cancel()
        }
        try {
            work.await().takeIf { current(plugin) }
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            watch.cancel()
        }
    }

/** Sound alone before sound with a picture, then the most bits. */
internal fun bestAudio(opened: Opened): OpenedFile? =
    opened.files
        .filter { it.role == Role.AUDIO || it.role == Role.MEDIA }
        .maxWithOrNull(compareBy({ it.mime.startsWith("audio/") }, { it.bitrate ?: 0 }))
