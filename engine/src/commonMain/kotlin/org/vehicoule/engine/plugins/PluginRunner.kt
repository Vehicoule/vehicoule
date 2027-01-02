package org.vehicoule.engine.plugins

import com.dokar.quickjs.binding.function
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Item
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Next
import org.vehicoule.api.Page
import org.vehicoule.api.Problem
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.Limits
import org.vehicoule.engine.withScript

/** One attempt may ask several plugins. A timed out fetch leaves the item worth trying again. */
internal class FetchTimeout : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FetchTimeout>

    var observed = false
}

/** [language] and [region] as in `fr` and `FR`. */
internal data class Locale(val language: String, val region: String)

/** One plugin as it is run: its code, and the hosts the user accepted. */
internal class Plugin(
    val id: String,
    val code: String,
    val hosts: List<String>,
    val generation: String? = null,
    val abilities: Set<Ability> = emptySet(),
)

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
    private val clock: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private val gate = ScriptGate(MAX_CONCURRENT_SCRIPTS)
    private val logs = MutableStateFlow<List<String>>(emptyList())
    private val rateLimitedUntil = MutableStateFlow<Map<String, ComparableTimeMark>>(emptyMap())
    /** How many times in a row, and when last, for each plugin and method. */
    private val refusals =
        MutableStateFlow<Map<Pair<String, String>, Pair<Int, ComparableTimeMark>>>(emptyMap())

    /** SHA-256 of code that got stuck while starting: not a second time before the app restarts. */
    private val stuck = MutableStateFlow<Set<String>>(emptySet())
    /** The calls whose script still runs though nobody waits for it. True: it holds its thread. */
    private val stopping = MutableStateFlow<Map<Job, Pair<String, Boolean>>>(emptyMap())
    private val _failing = MutableStateFlow<Set<String>>(emptySet())

    internal val failing: StateFlow<Set<String>> = _failing.asStateFlow()

    /** A new identity even when a file replaces another with the same version. */
    private val initial = Uuid.random().toString()
    private val replaced = MutableStateFlow<Map<String, String>>(emptyMap())

    /** One answer at a time: read as JSON, a hostile one takes far more memory than its size. */
    private val reading = Mutex()

    fun generation(id: String) = replaced.value[id] ?: initial

    fun current(plugin: Plugin) =
        plugin.generation == null || plugin.generation == generation(plugin.id)

    suspend fun awaitChange(plugin: Plugin) {
        replaced.first { !current(plugin) }
    }

    fun invalidate(id: String) = replaced.update { it + (id to Uuid.random().toString()) }

    internal fun clearState(pluginId: String) {
        invalidate(pluginId)
        stopping.update { pending -> pending.filterValues { it.first != pluginId } }
        _failing.update { it - pluginId }
        rateLimitedUntil.update { it - pluginId }
        refusals.update { all -> all.filterKeys { it.first != pluginId } }
    }

    /** Returns once [plugin] may be asked again, at once when it never said to slow down. */
    suspend fun awaitReady(plugin: String) {
        rateLimitedUntil.value[plugin]?.let { delay(-it.elapsedNow()) }
    }

    /** What the plugin says about itself, as JSON. Null when it does not start. */
    suspend fun manifest(code: String): String? {
        val digest = sha256Hex(code.encodeToByteArray())
        return gate
            .withSlot(plugin = "", isBackground = false, limits.totalMs) {
                if (digest in stuck.value) return@withSlot ""
                try {
                    withScript(
                            limits,
                            onStopping = { timedOut -> if (timedOut) stuck.update { it + digest } },
                            onStopped = { lost ->
                                stuck.update { if (lost) it + digest else it - digest }
                            },
                        ) {
                            limited {
                                js.evaluate<Any?>(withoutValue(code))
                                js.evaluate<String>(READ_MANIFEST_JS)
                            }
                        }
                        .takeIf { it.encodeToByteArray().size <= MAX_RETURN_BYTES }
                        .orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ""
                }
            }
            ?.takeIf { it.isNotEmpty() }
    }

    /** With [isWanted] false when its turn comes, the plugin is not asked. */
    suspend fun search(
        plugin: Plugin,
        query: SearchQuery,
        background: Boolean = false,
        isWanted: () -> Boolean = { true },
    ): Answer<ItemList> =
        call(plugin, "search", searchQueryJson(query, plugin.id), background, isWanted) { json ->
            parseItemList(json, plugin)?.let { Answer.Ok(it) }
                ?: Answer.Failed(Problem.PLUGIN_FAILED)
        }

    suspend fun browse(
        plugin: Plugin,
        at: At,
        universe: Universe,
        next: Next? = null,
    ): Answer<Page> =
        call(plugin, "browse", browseQueryJson(at, universe, next)) { json ->
            parsePage(json, plugin, universe)?.let { Answer.Ok(it) }
                ?: Answer.Failed(Problem.PLUGIN_FAILED)
        }

    /** With [next], only the rest of the content: the item is then the one that was asked. */
    suspend fun details(
        plugin: Plugin,
        item: Item,
        next: Next? = null,
    ): Answer<Details> =
        call(
            plugin,
            "details",
            refQueryJson(item.source?.id ?: item.id.value, item.kind, next),
        ) { json ->
            parseDetails(json, plugin, item, next)?.let { Answer.Ok(it) }
                ?: Answer.Failed(Problem.PLUGIN_FAILED)
        }

    suspend fun radio(
        plugin: Plugin,
        id: String,
        kind: Kind,
        next: Next? = null,
    ): Answer<ItemList> =
        call(plugin, "radio", refQueryJson(id, kind, next)) { json ->
            parseItemList(json, plugin)?.let { Answer.Ok(it) }
                ?: Answer.Failed(Problem.PLUGIN_FAILED)
        }

    suspend fun open(
        plugin: Plugin,
        id: String,
        kind: Kind,
        background: Boolean = false,
    ): Answer<Opened> =
        call(plugin, "open", refQueryJson(id, kind), background) { json ->
            parseOpened(json, plugin)
        }

    suspend fun lyrics(
        plugin: Plugin,
        track: Item,
        background: Boolean = false,
    ): Answer<List<FoundLyrics>> =
        call(plugin, "lyrics", wantedJson(track, plugin.id), background) { json ->
            parseLyrics(json)?.let { Answer.Ok(it) } ?: Answer.Failed(Problem.PLUGIN_FAILED)
        }

    /** The last lines plugins wrote, oldest first. For the diagnostics. */
    val log: List<String>
        get() = logs.value

    private suspend fun blocked(id: String): Boolean {
        // A new search can follow a cancellation before QuickJS has finished closing.
        val pending = stopping.first { (id to false) !in it.values }
        return (id to true) in pending.values
    }

    private suspend fun <T> call(
        plugin: Plugin,
        method: String,
        arg: JsonObject,
        background: Boolean = false,
        isWanted: () -> Boolean = { true },
        parse: (JsonElement) -> Answer<T>,
    ): Answer<T> {
        if (blocked(plugin.id)) return Answer.Failed(Problem.PLUGIN_FAILED)
        if (isRateLimited(plugin.id)) return Answer.Failed(Problem.TOO_MANY_REQUESTS)
        val round = replaced.value[plugin.id]
        val isCurrent = { replaced.value[plugin.id] == round }
        val waitMs = if (background) Long.MAX_VALUE else limits.totalMs
        var started = clock.markNow()
        val answer =
            gate.withSlot(plugin.id, background, waitMs) {
                if (blocked(plugin.id)) return@withSlot Answer.Failed(Problem.PLUGIN_FAILED)
                if (isRateLimited(plugin.id))
                    return@withSlot Answer.Failed(Problem.TOO_MANY_REQUESTS)
                if (!current(plugin) || !isWanted())
                    return@withSlot Answer.Failed(Problem.UNAVAILABLE)
                started = clock.markNow()
                runInSandbox(plugin, method, arg, isCurrent, parse) { retryMs ->
                    if (isCurrent()) rest(plugin.id to method, started, retryMs)
                }
            } ?: return Answer.Failed(Problem.UNAVAILABLE)
        if (!current(plugin)) return Answer.Failed(Problem.UNAVAILABLE)
        if (isCurrent()) recordOutcome(plugin.id, answer)
        if (answer is Answer.Ok)
            refusals.update { all ->
                val key = plugin.id to method
                if (all[key]?.let { it.second > started } == true) all else all - key
            }
        return answer
    }

    private suspend fun <T> runInSandbox(
        plugin: Plugin,
        method: String,
        arg: JsonObject,
        isCurrent: () -> Boolean,
        parse: (JsonElement) -> Answer<T>,
        onRateLimited: (retryMs: Long?) -> Unit,
    ): Answer<T> =
        withContext(Dispatchers.Default) {
            // Reading and checking what comes in is work too, and the caller may be the UI.
            val bridge = FetchBridge(GuardedHttp(http, plugin.hosts), limits.totalMs)
            var callLogs = 0
            val currentLocale = locale()
            // Child of caller's job so caller cancellation stops every in-flight fetch immediately.
            val requestsJob = SupervisorJob(coroutineContext.job)
            val requestsScope = CoroutineScope(coroutineContext + requestsJob)

            try {
                val raw =
                    withScript(
                        limits,
                        onStopping = { timedOut ->
                            stopping.update {
                                if (isCurrent()) it + (requestsJob to (plugin.id to timedOut))
                                else it
                            }
                        },
                        // Lost, it stays there: for good, or until it ends after all.
                        onStopped = { lost ->
                            stopping.update {
                                if (!lost) it - requestsJob
                                else if (requestsJob in it)
                                    it + (requestsJob to (plugin.id to true))
                                else it
                            }
                        },
                    ) {
                        limited {
                            js.evaluate<Any?>(withoutValue(plugin.code))
                            function(BRIDGE_FETCH) { args ->
                                val reqJson = args.firstOrNull() as? String ?: ""
                                requestsScope.async { bridge.handle(reqJson) }.await()
                            }
                            js.function(BRIDGE_LOG) { args ->
                                if (callLogs < MAX_LOGS_PER_CALL) {
                                    callLogs++
                                    appendLog(
                                        plugin.id,
                                        args.getOrNull(0) as? String,
                                        args.getOrNull(1) as? String,
                                    )
                                }
                            }
                            js.evaluate<String>(invokePluginJs(method, arg, currentLocale))
                        }
                    }
                reading.withLock {
                    handleRawResult(raw, bridge.observedErrors, parse, onRateLimited)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Answer.Failed(Problem.PLUGIN_FAILED)
            } finally {
                withContext(NonCancellable) { requestsJob.cancelAndJoin() }
            }
        }

    private suspend fun <T> handleRawResult(
        raw: String,
        observedFetchErrors: Set<String>,
        parse: (JsonElement) -> Answer<T>,
        onRateLimited: (retryMs: Long?) -> Unit,
    ): Answer<T> {
        if (raw.startsWith("O:")) {
            val payload = raw.substring(2)
            if (payload.encodeToByteArray().size > MAX_RETURN_BYTES) {
                return Answer.Failed(Problem.PLUGIN_FAILED)
            }
            val element =
                runCatching { Json.parseToJsonElement(payload) }.getOrNull()
                    ?: return Answer.Failed(Problem.PLUGIN_FAILED)
            return parse(element)
        }
        if (raw.startsWith("E:")) {
            val errObj =
                runCatching { Json.parseToJsonElement(raw.substring(2)) }.getOrNull() as? JsonObject
                    ?: return Answer.Failed(Problem.PLUGIN_FAILED)
            val code = errObj["code"].asJsonString() ?: return Answer.Failed(Problem.PLUGIN_FAILED)
            return when (code) {
                "not_found" -> Answer.Failed(Problem.NOT_FOUND)
                "unavailable" -> Answer.Failed(Problem.UNAVAILABLE)
                "rate_limited" -> {
                    onRateLimited(errObj["retryAfterMs"].asJsonLong())
                    Answer.Failed(Problem.TOO_MANY_REQUESTS)
                }
                // Fetch error codes are only accepted when host.fetch actually failed that way.
                "offline" ->
                    if ("offline" in observedFetchErrors) Answer.Failed(Problem.OFFLINE)
                    else Answer.Failed(Problem.PLUGIN_FAILED)
                "timeout" ->
                    if ("timeout" in observedFetchErrors) {
                        coroutineContext[FetchTimeout]?.observed = true
                        Answer.Failed(Problem.UNAVAILABLE)
                    } else Answer.Failed(Problem.PLUGIN_FAILED)
                else -> Answer.Failed(Problem.PLUGIN_FAILED)
            }
        }
        return Answer.Failed(Problem.PLUGIN_FAILED)
    }

    /** Calls made together are refused together: that counts once. */
    private fun rest(key: Pair<String, String>, started: ComparableTimeMark, askedMs: Long?) {
        val refused = refusals.updateAndGet { all ->
            val last = all[key]
            if (last != null && last.second > started) all
            else all + (key to ((last?.first ?: 0) + 1 to clock.markNow()))
        }
        val until = clock.markNow() + restMs(askedMs, refused.getValue(key).first).milliseconds
        rateLimitedUntil.update { it + (key.first to maxOf(until, it[key.first] ?: until)) }
    }

    private fun isRateLimited(pluginId: String): Boolean =
        rateLimitedUntil.value[pluginId]?.hasNotPassedNow() == true

    private fun recordOutcome(pluginId: String, answer: Answer<*>) {
        when {
            answer is Answer.Ok -> _failing.update { it - pluginId }
            answer is Answer.Failed && answer.problem == Problem.PLUGIN_FAILED ->
                _failing.update { it + pluginId }
        }
    }

    private fun appendLog(pluginId: String, level: String?, message: String?) {
        val safeLevel = if (level in LOG_LEVELS) level else "info"
        val line =
            "[$pluginId/$safeLevel] ${cleanText(message.orEmpty(), MAX_LOG_LINE_CHARS)}"
                .take(MAX_LOG_LINE_CHARS)
        logs.update { current ->
            if (current.size >= MAX_APP_LOGS) current.drop(current.size - MAX_APP_LOGS + 1) + line
            else current + line
        }
    }

    companion object {
        private const val MAX_CONCURRENT_SCRIPTS = 3
        private const val MAX_LOG_LINE_CHARS = 500
        private const val MAX_LOGS_PER_CALL = 50
        private const val MAX_APP_LOGS = 200
        private val LOG_LEVELS = setOf("debug", "info", "warn", "error")
    }
}

/**
 * What the server asked for, or 30 s. Twice as long at each refusal in a row, 10 minutes at most.
 */
internal fun restMs(askedMs: Long?, refusals: Int): Long {
    val first = (askedMs ?: 30_000L).coerceIn(1_000L, 600_000L)
    return (first shl (refusals - 1).coerceIn(0, 10)).coerceAtMost(600_000L)
}
