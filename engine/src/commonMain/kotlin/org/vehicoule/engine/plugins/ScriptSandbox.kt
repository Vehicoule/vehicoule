package org.vehicoule.engine.plugins

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
internal const val MAX_RETURN_BYTES = 8 * 1024 * 1024
private const val DEFAULT_FETCH_TIMEOUT_MS = 15_000L

internal val READ_MANIFEST_JS =
    """
    (() => {
      const p = globalThis.__vehicoulePlugin;
      if (!p || typeof p !== "object" || !p.manifest || typeof p.manifest !== "object") return "";
      const out = JSON.stringify(p.manifest);
      return typeof out === "string" ? out : "";
    })()
    """
        .trimIndent()

internal fun invokePluginJs(method: String, arg: JsonObject, locale: Locale): String {
    val methodJson = JsonPrimitive(method).toString()
    val argJson = JsonPrimitive(arg.toString()).toString()
    val langJson = JsonPrimitive(locale.language).toString()
    val regionJson = JsonPrimitive(locale.region).toString()
    return """
        await (async () => {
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
              const raw = await _f(JSON.stringify(req));
              const res = JSON.parse(raw);
              if (!res.ok) {
                const err = new Error(res.code);
                err.code = res.code;
                throw err;
              }
              return { status: res.status, headers: res.headers, body: res.body };
            },
            log: (level, message) => {
              _l(String(level), String(message));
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
        })()
    """
        .trimIndent()
}

internal class FetchBridge(
    private val guarded: GuardedHttp,
    private val maxTimeoutMs: Long,
) {
    private val mutex = Mutex()
    private val semaphore = Semaphore(MAX_CONCURRENT_FETCHES)
    private var count = 0
    val observedErrors: MutableSet<String> = HashSet()

    suspend fun handle(reqJson: String): String {
        val allowed = mutex.withLock {
            if (count >= MAX_FETCHES_PER_CALL) {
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
                guarded.send(req).use { reply ->
                    val bytes = readBounded(reply, MAX_FETCH_BYTES)
                    val text = bytes?.decodeToString()
                    if (text == null || text.length > MAX_FETCH_BYTES) {
                        mutex.withLock { observedErrors += "blocked" }
                        return@withPermit errorJson("blocked")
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpFailed) {
                val code =
                    when (e.reason) {
                        HttpFailed.Reason.OFFLINE -> "offline"
                        HttpFailed.Reason.TIMEOUT -> "timeout"
                        HttpFailed.Reason.BLOCKED,
                        HttpFailed.Reason.FAILED -> "blocked"
                    }
                mutex.withLock { observedErrors += code }
                errorJson(code)
            } catch (_: Exception) {
                mutex.withLock { observedErrors += "blocked" }
                errorJson("blocked")
            }
        }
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
 * Limits concurrent script execution to [max], gives foreground calls priority, and reserves the
 * last free slot for foreground calls so background work cannot starve them.
 */
internal class ScriptGate(private val max: Int) {
    private val mutex = Mutex()
    private var active = 0
    private val foreground = ArrayDeque<CompletableDeferred<Unit>>()
    private val background = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun <T> withSlot(background: Boolean, block: suspend () -> T): T {
        acquire(background)
        try {
            return block()
        } finally {
            withContext(NonCancellable) { release() }
        }
    }

    private suspend fun acquire(isBackground: Boolean) {
        val waiter = mutex.withLock {
            val canEnter =
                if (isBackground) {
                    active < max - 1 && foreground.isEmpty() && background.isEmpty()
                } else {
                    active < max && foreground.isEmpty()
                }
            if (canEnter) {
                active++
                return
            }
            CompletableDeferred<Unit>().also {
                if (isBackground) background.addLast(it) else foreground.addLast(it)
            }
        }
        try {
            waiter.await()
        } catch (e: CancellationException) {
            val granted =
                withContext(NonCancellable) {
                    mutex.withLock {
                        val queue = if (isBackground) background else foreground
                        if (queue.remove(waiter)) false
                        else waiter.isCompleted && !waiter.isCancelled
                    }
                }
            if (granted) withContext(NonCancellable) { release() }
            throw e
        }
    }

    private suspend fun release() {
        mutex.withLock {
            active--
            while (active < max && foreground.isNotEmpty()) {
                if (foreground.removeFirst().complete(Unit)) active++
            }
            while (active < max - 1 && foreground.isEmpty() && background.isNotEmpty()) {
                if (background.removeFirst().complete(Unit)) active++
            }
        }
    }
}
