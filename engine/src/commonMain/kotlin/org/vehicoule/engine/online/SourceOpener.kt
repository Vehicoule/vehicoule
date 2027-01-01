package org.vehicoule.engine.online

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.Media
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Playable
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.Talk
import org.vehicoule.engine.plugins.GuardedHttp
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Opened
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.Role

/** The file on the device, else the plugins. The other way round once it could not be played. */
internal class SourceOpener(
    private val files: Opener,
    private val plugins: PluginOpener,
) : Opener {
    override suspend fun open(item: Item, fresh: Boolean): Answer<Playable> {
        val file = files.open(item, fresh)
        if (!fresh && file is Answer.Ok) return file
        return when (val answer = plugins.open(item, fresh) { bestAudio(it) != null }) {
            is Answer.Failed -> file as? Answer.Ok ?: answer
            is Answer.Ok -> {
                val (opened, http) = answer.value
                val best = checkNotNull(bestAudio(opened))
                val media = Media(best.url, best.headers, best.mime, http)
                Answer.Ok(Playable(media, opened.expiresAtMs, opened.talkIn(item)))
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
    private val now: () -> Long,
) {
    private data class Key(
        val plugin: String,
        val generation: String?,
        val id: String,
        val kind: Kind,
    )

    /** In memory only. The oldest goes first. */
    private val kept = MutableStateFlow(emptyMap<Key, OpenedBy>())

    /**
     * The first that has the item and gives something [usable], in the user's order. The item is
     * looked for in those that do not know it yet. What is doubtful is never opened. A plugin that
     * goes away meanwhile is passed over; what it opened before keeps working.
     *
     * An address is asked for once, until it expires or is refused. [fresh] asks for another.
     */
    suspend fun open(
        item: Item,
        fresh: Boolean = false,
        background: Boolean = false,
        usable: (Opened) -> Boolean,
    ): Answer<OpenedBy> {
        val able = plugins.able(item.universe, Ability.OPEN)
        return finder.first(item, able, background, touched = true) { plugin, id ->
            val key = Key(plugin.id, plugin.generation, id, item.kind)
            val before = kept.value[key]
            if (!fresh && before != null && before.opened.outlives(item) && usable(before.opened))
                return@first Answer.Ok(before)
            when (val answer = runner.open(plugin, id, item.kind, background)) {
                is Answer.Failed -> answer
                is Answer.Ok -> {
                    val opened = OpenedBy(answer.value, Watched(key, answer.value, plugin.hosts))
                    // Another call may have brought a newer one meanwhile.
                    if (fresh || kept.value[key] === before) keep(key, opened)
                    if (usable(opened.opened)) Answer.Ok(opened)
                    else Answer.Failed(Problem.UNAVAILABLE)
                }
            }
        }
    }

    /** Long enough to be played whole from now on. Without a date, nobody knows. */
    private fun Opened.outlives(item: Item): Boolean =
        expires() > now() + (item.durationMs ?: 0) + 60_000

    private fun Opened.expires(): Long = expiresAtMs ?: 0

    private fun keep(key: Key, opened: OpenedBy) = kept.update { before ->
        val others = (before - key).filterValues { it.opened.expires() > now() }
        if (opened.opened.expiresAtMs == null) return@update others
        others.entries.drop((others.size - KEPT + 1).coerceAtLeast(0)).associate { it.toPair() } +
            (key to opened)
    }

    /** An address that its server refuses, whatever the reason, is not given again. */
    private inner class Watched(private val key: Key, opened: Opened, hosts: List<String>) : Http {
        private val guarded = GuardedHttp(http, hosts)
        // A cover goes through here too.
        private val addresses = opened.files.mapTo(HashSet()) { it.url }

        override suspend fun send(request: Request): Reply {
            val reply = guarded.send(request)
            if (reply.status >= 400 && request.url in addresses)
                kept.update { if (it[key]?.http === this) it - key else it }
            return reply
        }
    }

    private companion object {
        const val KEPT = 100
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

/** What the player jumps over by itself. Only music has it. */
internal fun Opened.talkIn(item: Item): List<Talk> =
    if (item.universe != Universe.MUSIC) emptyList()
    else skip.filter { it.part == "other" }.map { Talk(it.fromMs, it.toMs) }

/** Sound alone before sound with a picture, then the most bits. */
internal fun bestAudio(opened: Opened): OpenedFile? =
    opened.files
        .filter { it.role == Role.AUDIO || it.role == Role.MEDIA }
        .maxWithOrNull(compareBy({ it.mime.startsWith("audio/") }, { it.bitrate ?: 0 }))
