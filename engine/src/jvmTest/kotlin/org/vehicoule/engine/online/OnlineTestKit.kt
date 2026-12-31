package org.vehicoule.engine.online

import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.FakeNetwork
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Request
import org.vehicoule.engine.library.FakeFolders
import org.vehicoule.engine.playback.FakeSound
import org.vehicoule.engine.plugins.FakeHttp
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.plugins.JvmSignatures
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.makePluginJs

internal const val MINUTE_MS = 60_000L
internal const val DAY_MS = 86_400_000L
internal const val AWAIT_MS = 5_000L

/**
 * Drives [LocalEngine] through its public [org.vehicoule.api.Engine] border with controllable clock
 * and locale so time-based rules (10 min, 30 days) and language caches run in milliseconds.
 */
internal class OnlineHarness(
    initialConnection: Connection = Connection.FREE,
    initialLocale: Locale = Locale("en", "US"),
) {
    val folder: File = Files.createTempDirectory("vehicoule-online").toFile()
    val dbPath: String = File(folder, "library.db").path
    val http = FakeHttp()
    val network = FakeNetwork(initialConnection)
    val folders = FakeFolders()
    @Volatile var clock: Long = 1_700_000_000_000L
    @Volatile var locale: Locale = initialLocale

    /** The one of the engine that runs. */
    lateinit var database: Database
        private set

    suspend fun run(
        autoStart: Boolean = true,
        block: suspend LocalEngine.(FakeSound) -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        database = Database(dbPath)
        val sound = FakeSound(autoStart = autoStart)
        val device = Device(http, network, folders, DiskFiles(File(folder, "downloads")), sound)
        val engine = LocalEngine(database, device, JvmSignatures, { locale }, { clock }, scope)
        try {
            engine.restored()
            engine.block(sound)
            engine.flush()
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            database.close()
        }
    }

    fun close() {
        folder.deleteRecursively()
    }
}

internal suspend fun LocalEngine.install(code: String) {
    val read = assertIs<Answer.Ok<AvailablePlugin>>(plugins.read(code.encodeToByteArray()))
    assertEquals(Answer.Ok(Unit), plugins.install(read.value))
}

internal suspend fun LocalEngine.searchDone(
    text: String,
    universe: Universe = Universe.MUSIC,
    kinds: Set<Kind> = emptySet(),
): Found = withTimeout(AWAIT_MS) { online.search(text, universe, kinds).first { !it.loading } }

internal suspend fun LocalEngine.playAndAwaitSettled(item: Item): PlayerState {
    val previous = player.state.value.current?.id
    player.play(listOf(item))
    val state =
        player.state.awaitFirst {
            val current = it.current?.id
            current != null && current != previous && it.status != Status.LOADING
        }
    assertEquals(item.id, state.current?.item?.id)
    return state
}

internal suspend fun <T> Flow<T>.awaitFirst(
    timeoutMs: Long = AWAIT_MS,
    predicate: (T) -> Boolean,
): T = withTimeout(timeoutMs) { first(predicate) }

/** Routes `open` requests of `north.js` onto [http]. */
internal fun routeNorthOpen(http: FakeHttp) {
    for (id in listOf("t1", "t2", "t3", "t4", "t5")) {
        http.routeText(
            "https://api.north.example/open/$id",
            """{"files":[{"url":"https://north.example/$id.mp3","mime":"audio/mpeg","role":"audio"}]}""",
        )
    }
    http.routeText(
        "https://api.north.example/open/f1",
        """{"files":[{"url":"https://north.example/f1.mp4","mime":"video/mp4","role":"media"}]}""",
    )
}

/**
 * Generates a plugin whose every declared method forwards its JSON argument to
 * `https://<id>.example/<method>` via `host.fetch`, letting tests inspect calls and control answers
 * without sharing state inside QuickJS.
 */
internal fun bridgePluginJs(
    id: String,
    version: Int = 1,
    universes: List<String> = listOf("music"),
    methods: List<String> = listOf("search", "open"),
    hosts: List<String> = listOf("$id.example"),
): String {
    val handlers =
        methods.joinToString(",\n") { method ->
            """
            async $method(arg, host) {
              const res = await host.fetch("https://$id.example/$method", {
                method: "POST",
                body: JSON.stringify({ arg, locale: host.locale }),
              });
              if (res.status === 404) throw Object.assign(new Error("not_found"), { code: "not_found" });
              if (res.status === 429) throw Object.assign(new Error("rate_limited"), {
                code: "rate_limited",
                retryAfterMs: Number(res.body || "1000"),
              });
              if (res.status === 503) throw Object.assign(new Error("unavailable"), { code: "unavailable" });
              if (res.status >= 500) throw new Error("boom");
              return JSON.parse(res.body);
            }
            """
                .trimIndent()
        }
    return makePluginJs(
        id = id,
        version = version,
        universes = universes,
        methods = methods,
        hosts = hosts,
        body = handlers,
    )
}

internal fun Request.bodyJson(): JsonObject =
    Json.parseToJsonElement(checkNotNull(body).decodeToString()) as JsonObject

internal fun JsonObject.likeTitle(): String =
    getValue("arg").jsonObject.getValue("like").jsonObject.getValue("title").jsonPrimitive.content

internal fun FakeHttp.callsTo(url: String): List<Request> = requests.filter { it.url == url }

internal fun FakeHttp.routeMethod(
    pluginId: String,
    method: String,
    handler: suspend (JsonObject) -> FakeReply,
) {
    route("https://$pluginId.example/$method") { req -> handler(req.bodyJson()) }
}

internal fun openAudioJson(url: String, mime: String = "audio/mpeg"): String =
    """{"files":[{"url":"$url","mime":"$mime","role":"audio"}]}"""
