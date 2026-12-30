package org.vehicoule.engine.online

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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
        var problem = Problem.NOT_FOUND
        for (plugin in plugins.able(item.universe, Ability.OPEN)) {
            val answer = whileThere(plugin) { open(item, plugin, background, usable) } ?: continue
            if (answer is Answer.Ok) return answer
            // Not having it is no failure: the one before says more.
            if (answer is Answer.Failed && answer.problem != Problem.NOT_FOUND)
                problem = answer.problem
        }
        return Answer.Failed(problem)
    }

    private suspend fun open(
        item: Item,
        plugin: Plugin,
        background: Boolean,
        usable: (Opened) -> Boolean,
    ): Answer<OpenedBy> {
        val id =
            when (val found = finder.find(item, plugin, background, touched = true)) {
                is Answer.Failed -> return found
                is Answer.Ok -> found.value
            }
        return when (val answer = runner.open(plugin, id, item.kind, background)) {
            is Answer.Failed -> answer
            is Answer.Ok ->
                if (usable(answer.value))
                    Answer.Ok(OpenedBy(answer.value, GuardedHttp(http, plugin.hosts)))
                else Answer.Failed(Problem.UNAVAILABLE)
        }
    }

    /**
     * Null when the user removes or disables [plugin] before the end: [block] then stops at once.
     */
    private suspend fun <T : Any> whileThere(plugin: Plugin, block: suspend () -> T): T? {
        val isThere = plugins.isThere(plugin.id)
        if (!isThere.first()) return null
        val answer = coroutineScope {
            val work = async { block() }
            val watch = launch {
                isThere.first { !it }
                work.cancel()
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                // The caller itself may be the one who stops.
                ensureActive()
                null
            } finally {
                watch.cancel()
            }
        }
        // Both may have come at the same time.
        return answer?.takeIf { isThere.first() }
    }
}

/** Sound alone before sound with a picture, then the most bits. */
internal fun bestAudio(opened: Opened): OpenedFile? =
    opened.files
        .filter { it.role == Role.AUDIO || it.role == Role.MEDIA }
        .maxWithOrNull(compareBy({ it.mime.startsWith("audio/") }, { it.bitrate ?: 0 }))
