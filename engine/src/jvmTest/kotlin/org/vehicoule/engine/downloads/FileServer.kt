package org.vehicoule.engine.downloads

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Request
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.headerIgnoreCase
import org.vehicoule.engine.plugins.makePluginJs

internal const val SITE = "https://quay.example"
internal const val TAG = "\"first\""
internal const val MODIFIED = "Tue, 03 Dec 2024 12:00:00 GMT"
internal const val CHUNK = 8192

internal class Gate {
    val reached = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    suspend fun stop() {
        reached.complete(Unit)
        released.await()
    }

    fun release() {
        released.complete(Unit)
    }
}

internal fun original(key: String, size: Int = 3 * CHUNK + 19) =
    Random(key.hashCode()).nextBytes(size)

internal data class Asset(
    val key: String,
    val role: String = "audio",
    val mime: String = "audio/ogg",
    val bitrate: Int = 128,
    val height: Int = 0,
    val bytes: Int? = null,
) {
    fun json(ticket: Int) =
        """
        {"url":"$SITE/file/$key?ticket=$ticket","role":"$role","mime":"$mime",
         "headers":{"X-Pier":"east"},"bitrate":$bitrate,"height":$height,"bytes":$bytes}
    """
            .trimIndent()
}

internal data class Transfer(val request: Request, val key: String, val number: Int, val at: Long) {
    lateinit var reply: FakeReply
    val range = request.headerIgnoreCase("Range")
    val validator = request.headerIgnoreCase("If-Range")
    val offset = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
    val last = range?.substringAfter('-')?.toIntOrNull()
}

/** A cut throws, whereas a short body ends normally. Both keep the original announced size. */
internal data class Response(
    val body: ByteArray,
    val tag: String? = TAG,
    val modified: String? = null,
    val ignoreRange: Boolean = false,
    val ignoreIfRange: Boolean = false,
    val error: Int? = null,
    val cut: Int? = null,
    val total: Int = body.size,
    val length: Int? = null,
    val announceLength: Boolean = true,
    val contentRange: String? = null,
    val chunk: Int = CHUNK,
    val beforeRead: suspend (Int) -> Unit = {},
) {
    fun reply(call: Transfer): FakeReply {
        if (error != null) return FakeReply(status = error)
        val partial =
            !ignoreRange &&
                call.range != null &&
                (ignoreIfRange ||
                    call.validator == null ||
                    (call.validator == tag && !call.validator.startsWith("W/")) ||
                    call.validator == modified)
        val from = if (partial) call.offset else 0
        val stop = if (partial && call.last != null) minOf(total, call.last + 1) else total
        if (from >= total) return FakeReply(416, mapOf("content-range" to "bytes */$total"))
        val headers = buildMap {
            if (announceLength) put("content-length", (length ?: (stop - from)).toString())
            if (partial) put("content-range", contentRange ?: "bytes $from-${stop - 1}/$total")
            if (tag != null) put("etag", tag)
            if (modified != null) put("last-modified", modified)
        }
        // Without an end asked for, it may send more than it said.
        val sent = if (stop < total) minOf(body.size, stop) else body.size
        var position = from
        return FakeReply(if (partial) 206 else 200, headers) {
            beforeRead(position)
            if (cut != null && position >= cut) throw HttpFailed(HttpFailed.Reason.FAILED)
            if (position >= sent) return@FakeReply null
            val end = minOf(sent, position + chunk, cut ?: Int.MAX_VALUE)
            body.copyOfRange(position, end).also { position = end }
        }
    }
}

internal class FileServer(private val now: () -> Long) {
    val calls = CopyOnWriteArrayList<Transfer>()
    val opens = CopyOnWriteArrayList<String>()
    private val ticket = AtomicInteger()
    private val attempts = ConcurrentHashMap<String, AtomicInteger>()
    var assets: (String) -> List<Asset> = { listOf(Asset(it)) }
    var resolve: (String) -> Int = { 200 }
    var respond: suspend (Transfer) -> Response = { Response(original(it.key)) }
    var expiresAt: Long? = null
    /** As the contract has it. */
    var skip = "[]"
    var members = listOf("reed", "rope", "sail")
    val http = FakeHttp { request ->
        val path = request.url.removePrefix("$SITE/").substringBefore('?')
        val key = path.substringAfter('/')
        when (path.substringBefore('/')) {
            "open" -> {
                opens += key
                val number = ticket.incrementAndGet()
                val files = assets(key).joinToString(",") { it.json(number) }
                FakeReply.text(
                    """{"files":[$files],"expiresAt":$expiresAt,"skip":$skip}""",
                    status = resolve(key),
                )
            }
            "file" -> {
                val n = attempts.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()
                val call = Transfer(request, key, n, now())
                calls += call
                respond(call).reply(call).also { call.reply = it }
            }
            "page" -> FakeReply.text(members.joinToString(",") { "\"$it\"" }.let { "[$it]" })
            else -> FakeReply(404)
        }
    }

    val plugin = plugin("quay")

    fun plugin(id: String) =
        makePluginJs(
            id,
            hosts = listOf("quay.example"),
            universes = listOf("music", "video", "books"),
            methods = listOf("open", "details", "lyrics"),
            body =
                """
            async open({ id }, host) {
              const reply = await host.fetch("$SITE/open/" + encodeURIComponent(id));
              if (reply.status === 404) throw { code: "not_found" };
              if (reply.status === 410) throw { code: "unavailable" };
              if (reply.status === 429) throw { code: "rate_limited", retryAfterMs: 1000 };
              if (reply.status !== 200) throw new Error();
              return JSON.parse(reply.body);
            },
            async details({ id, kind, next }, host) {
              const universe = kind === "series" ? "video" : "music";
              const i = Number(next || 0);
              const keys = JSON.parse((await host.fetch("$SITE/page/" + id + "/" + i)).body);
              const child = keys[i];
              return { item: { id, kind, universe, title: id },
                content: { items: [{ id: child, title: child, universe,
                  kind: kind === "series" ? "episode" : "track" }],
                  next: i + 1 < keys.length ? String(i + 1) : undefined } };
            },
            async lyrics({ title }, host) {
              const reply = await host.fetch("$SITE/lyrics/" + encodeURIComponent(title));
              if (reply.status !== 200) throw { code: "not_found" };
              return [{ title, creators: ["Bay Glass"], durationMs: 120000, plain: reply.body }];
            }
        """
                    .trimIndent(),
        )
}
