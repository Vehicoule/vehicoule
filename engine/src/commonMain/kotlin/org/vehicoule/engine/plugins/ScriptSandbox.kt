package org.vehicoule.engine.plugins

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Request

internal const val BRIDGE_FETCH = "__vFetch"
internal const val BRIDGE_LOG = "__vLog"
internal const val MAX_FETCHES_PER_CALL = 64
internal const val MAX_CONCURRENT_FETCHES = 8
internal const val MAX_FETCH_BYTES = 4 * 1024 * 1024
/** Read as JSON, tiny objects take thirty times more. */
internal const val MAX_RETURN_BYTES = 2 * 1024 * 1024
/** Of all requests and answers of one call: what waits for the script stays in the app's memory. */
internal const val MAX_FETCH_BYTES_PER_CALL = 16 * 1024 * 1024
private const val DEFAULT_FETCH_TIMEOUT_MS = 15_000L

/**
 * The last value of a script is copied into the memory of the app, out of every limit, and an array
 * seen twice is copied twice: `a = [a, a]` forty times fills it.
 */
internal fun withoutValue(code: String): String = "$code\n;0"

internal val READ_MANIFEST_JS =
    """
    (() => {
      const p = globalThis.__vehicoulePlugin;
      if (!p || typeof p !== "object" || !p.manifest || typeof p.manifest !== "object") return "";
      const out = JSON.stringify(p.manifest);
      if (typeof out !== "string") return "";
      const { methods } = JSON.parse(out);
      if (!Array.isArray(methods)) return "";
      for (const method of methods) {
        if (typeof method !== "string" || typeof p[method] !== "function") return "";
      }
      return out;
    })()
    """
        .trimIndent()

/** Only plain text crosses to the app, whatever built-in function the plugin replaced. */
internal fun invokePluginJs(method: String, arg: JsonObject, locale: Locale): String {
    val methodJson = JsonPrimitive(method).toString()
    val argJson = JsonPrimitive(arg.toString()).toString()
    val langJson = JsonPrimitive(locale.language).toString()
    val regionJson = JsonPrimitive(locale.region).toString()
    return """
        "" + (await (async () => {
          const _f = globalThis.$BRIDGE_FETCH;
          const _l = globalThis.$BRIDGE_LOG;
          delete globalThis.$BRIDGE_FETCH;
          delete globalThis.$BRIDGE_LOG;
          const p = globalThis.__vehicoulePlugin;
          if (!p || typeof p !== "object" || typeof p[$methodJson] !== "function") {
            return 'E:{"code":"changed"}';
          }
          const host = Object.freeze({
            locale: Object.freeze({ language: $langJson, region: $regionJson }),
            fetch: async (url, options) => {
              const req = { url };
              if (options && typeof options === "object") {
                if (options.method !== undefined) req.method = options.method;
                if (options.headers !== undefined) req.headers = options.headers;
                if (options.body !== undefined) req.body = options.body;
                if (options.timeoutMs !== undefined) req.timeoutMs = options.timeoutMs;
              }
              const raw = await _f("" + JSON.stringify(req));
              const res = JSON.parse(raw);
              if (!res.ok) {
                const err = new Error(res.code);
                err.code = res.code;
                throw err;
              }
              return { status: res.status, headers: res.headers, body: res.body };
            },
            log: (level, message) => {
              _l("" + level, "" + message);
            },
          });
          try {
            const value = await p[$methodJson](JSON.parse($argJson), host);
            if (value === undefined) return 'E:{"code":"changed"}';
            const out = JSON.stringify(value);
            if (typeof out !== "string" || out.length > $MAX_RETURN_BYTES) {
              return 'E:{"code":"changed"}';
            }
            return "O:" + out;
          } catch (e) {
            const code = e && typeof e === "object" && typeof e.code === "string" ? e.code : "changed";
            const retry = e && typeof e === "object" && typeof e.retryAfterMs === "number" && Number.isFinite(e.retryAfterMs)
              ? e.retryAfterMs
              : undefined;
            return "E:" + JSON.stringify(retry === undefined ? { code } : { code, retryAfterMs: retry });
          }
        })())
    """
        .trimIndent()
}

internal class FetchBridge(
    private val guarded: GuardedHttp,
    private val maxTimeoutMs: Long,
) {
    private val mutex = Mutex()
    private val semaphore = Semaphore(MAX_CONCURRENT_FETCHES)
    // Bound input waiting for a permit separately from bytes sent and received.
    private var inputLeft = MAX_FETCH_BYTES_PER_CALL
    private var count = 0
    private var sends = 0
    private var bytesLeft = MAX_FETCH_BYTES_PER_CALL
    val observedErrors: MutableSet<String> = HashSet()

    suspend fun handle(reqJson: String): String {
        val allowed = mutex.withLock {
            inputLeft -= minOf(reqJson.length, inputLeft + 1)
            if (count >= MAX_FETCHES_PER_CALL || inputLeft < 0) {
                observedErrors += "blocked"
                false
            } else {
                count++
                true
            }
        }
        if (!allowed) return errorJson("blocked")
        val req =
            parseRequest(reqJson)
                ?: run {
                    mutex.withLock { observedErrors += "blocked" }
                    return errorJson("blocked")
                }
        return semaphore.withPermit {
            try {
                // For all of it: an answer that drips never makes a single read late.
                withTimeoutOrNull(req.timeoutMs) {
                    guarded.send(req, ::reserveSend).use { reply ->
                        val bytes = readBounded(reply, MAX_FETCH_BYTES, ::take)
                        val text = bytes?.decodeToString()
                        // As JSON, a control character takes six.
                        if (text == null || !take(5 * text.count { it < ' ' })) {
                            mutex.withLock { observedErrors += "blocked" }
                            return@withTimeoutOrNull errorJson("blocked")
                        }
                        buildJsonObject {
                            put("ok", true)
                            put("status", reply.status)
                            put(
                                "headers",
                                buildJsonObject {
                                    reply.headers.forEach { (k, v) -> put(k.lowercase(), v) }
                                },
                            )
                            put("body", text)
                        }
                            .toString()
                    }
                } ?: throw HttpFailed(HttpFailed.Reason.TIMEOUT)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpFailed) {
                val code =
                    when (e.reason) {
                        HttpFailed.Reason.OFFLINE -> "offline"
                        // To a plugin, a server that refuses is a server that does not answer.
                        HttpFailed.Reason.TIMEOUT,
                        HttpFailed.Reason.FAILED -> "timeout"
                        HttpFailed.Reason.BLOCKED -> "blocked"
                    }
                mutex.withLock { observedErrors += code }
                errorJson(code)
            } catch (_: Exception) {
                mutex.withLock { observedErrors += "blocked" }
                errorJson("blocked")
            }
        }
    }

    private suspend fun reserveSend(bytes: Int) {
        mutex.withLock {
            if (sends >= MAX_FETCHES_PER_CALL || bytes > bytesLeft) {
                throw HttpFailed(HttpFailed.Reason.BLOCKED)
            }
            sends++
            bytesLeft -= bytes
        }
    }

    private suspend fun take(bytes: Int): Boolean = mutex.withLock {
        bytesLeft -= minOf(bytes, bytesLeft + 1)
        bytesLeft >= 0
    }

    private fun parseRequest(raw: String): Request? {
        val obj =
            runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val url = obj["url"].asJsonString() ?: return null
        val method = obj["method"].asJsonString() ?: "GET"
        if (method != "GET" && method != "POST" && method != "HEAD") return null
        val headers =
            when (val h = obj["headers"]) {
                null,
                JsonNull -> emptyMap()
                is JsonObject -> {
                    val map = LinkedHashMap<String, String>(h.size)
                    for ((k, v) in h) {
                        map[k] = v.asJsonString() ?: return null
                    }
                    map
                }
                else -> return null
            }
        val body =
            when (val b = obj["body"]) {
                null,
                JsonNull -> null
                else -> (b.asJsonString() ?: return null).encodeToByteArray()
            }
        val timeoutMs =
            obj["timeoutMs"].asJsonLong()?.coerceIn(1L, maxTimeoutMs.coerceAtLeast(1L))
                ?: DEFAULT_FETCH_TIMEOUT_MS
        return Request(
            url = url,
            method = method,
            headers = headers,
            body = body,
            timeoutMs = timeoutMs,
        )
    }

    private fun errorJson(code: String): String = buildJsonObject {
        put("ok", false)
        put("code", code)
    }
        .toString()
}

/**
 * At most [max] scripts at once. Calls in the background leave the last place to the others, and so
 * does any single plugin, however many calls it gets.
 */
internal class ScriptGate(private val max: Int) {
    private class Waiter(val plugin: String) {
        val turn = CompletableDeferred<Unit>()
    }

    private val mutex = Mutex()
    private val running = ArrayList<String>()
    private val foreground = ArrayDeque<Waiter>()
    private val background = ArrayDeque<Waiter>()

    /** Null when no place was free for [waitMs]. */
    suspend fun <T : Any> withSlot(
        plugin: String,
        isBackground: Boolean,
        waitMs: Long,
        block: suspend () -> T,
    ): T? {
        var entered = false
        try {
            withTimeoutOrNull(waitMs) {
                acquire(plugin, isBackground)
                entered = true
            }
            return if (entered) block() else null
        } finally {
            if (entered) withContext(NonCancellable) { release(plugin) }
        }
    }

    private fun isFree(plugin: String, isBackground: Boolean) =
        running.size < (if (isBackground) max - 1 else max) &&
            running.count { it == plugin } < (if (isBackground) 1 else max - 1)

    private suspend fun acquire(plugin: String, isBackground: Boolean) {
        val queue = if (isBackground) background else foreground
        val waiter = mutex.withLock {
            if (isFree(plugin, isBackground)) {
                running += plugin
                return
            }
            Waiter(plugin).also(queue::addLast)
        }
        try {
            waiter.turn.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val wasWaiting = mutex.withLock { queue.remove(waiter) }
                if (!wasWaiting) release(plugin)
            }
            throw e
        }
    }

    private suspend fun release(plugin: String) = mutex.withLock {
        running -= plugin
        while (true) {
            val first = foreground.firstOrNull { isFree(it.plugin, false) }
            val next = first ?: background.firstOrNull { isFree(it.plugin, true) } ?: break
            if (first != null) foreground.remove(next) else background.remove(next)
            running += next.plugin
            next.turn.complete(Unit)
        }
    }
}
