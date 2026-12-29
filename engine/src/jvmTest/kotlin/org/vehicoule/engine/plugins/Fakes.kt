package org.vehicoule.engine.plugins

import app.cash.sqldelight.db.QueryResult
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vehicoule.engine.Database
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.sha256

private val SpkiEd25519Prefix =
    byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

internal class FakeReply(
    override val status: Int = 200,
    headers: Map<String, String> = emptyMap(),
    private val chunks: List<ByteArray> = emptyList(),
    private val onRead: (suspend (Int) -> ByteArray?)? = null,
) : Reply {
    override val headers: Map<String, String> = headers.mapKeys { it.key.lowercase() }
    private var index = 0
    private val closedFlag = AtomicBoolean(false)

    val closed: Boolean
        get() = closedFlag.get()

    override suspend fun read(): ByteArray? {
        if (onRead != null) return onRead.invoke(index++)
        return if (index < chunks.size) chunks[index++] else null
    }

    override fun close() {
        closedFlag.set(true)
    }

    companion object {
        fun text(
            body: String,
            status: Int = 200,
            headers: Map<String, String> = emptyMap(),
        ): FakeReply = bytes(body.encodeToByteArray(), status, headers)

        fun bytes(
            body: ByteArray,
            status: Int = 200,
            headers: Map<String, String> = emptyMap(),
        ): FakeReply = FakeReply(status, headers, if (body.isEmpty()) emptyList() else listOf(body))
    }
}

internal class FakeHttp(
    var fallback: suspend (Request) -> Reply = { FakeReply.text("", status = 404) },
) : Http {
    private val routes = ConcurrentHashMap<String, suspend (Request) -> Reply>()
    private val recordedRequests = CopyOnWriteArrayList<Request>()
    private val recordedReplies = CopyOnWriteArrayList<FakeReply>()

    val requests: List<Request>
        get() = recordedRequests.toList()

    val replies: List<FakeReply>
        get() = recordedReplies.toList()

    fun route(url: String, handler: suspend (Request) -> Reply) {
        routes[url] = handler
    }

    fun routeText(
        url: String,
        body: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ) = route(url) { FakeReply.text(body, status, headers) }

    fun routeBytes(
        url: String,
        body: ByteArray,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ) = route(url) { FakeReply.bytes(body, status, headers) }

    fun routeFailure(url: String, reason: HttpFailed.Reason) =
        route(url) { throw HttpFailed(reason) }

    fun clearRecorded() {
        recordedRequests.clear()
        recordedReplies.clear()
    }

    override suspend fun send(request: Request): Reply {
        recordedRequests += request
        val handler = routes[request.url] ?: fallback
        val reply = handler(request)
        if (reply is FakeReply) recordedReplies += reply
        return reply
    }
}

/** On-the-fly Java Ed25519 key pair; never written to a file. */
internal class SigningKey {
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    val publicKey: ByteArray =
        pair.public.encoded.let { encoded ->
            check(encoded.size == 44 && encoded.copyOf(12).contentEquals(SpkiEd25519Prefix))
            encoded.copyOfRange(12, 44)
        }

    val publicKeyBase64: String = Base64.getEncoder().encodeToString(publicKey)

    fun sign(message: ByteArray): ByteArray =
        Signature.getInstance("Ed25519").run {
            initSign(pair.private)
            update(message)
            sign()
        }

    fun signBase64(message: ByteArray): String = Base64.getEncoder().encodeToString(sign(message))
}

internal val JvmSignatures = Signatures { publicKey, message, signature ->
    if (publicKey.size != 32 || signature.size != 64) return@Signatures false
    try {
        val key =
            KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(SpkiEd25519Prefix + publicKey))
        Signature.getInstance("Ed25519").run {
            initVerify(key)
            update(message)
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    sha256(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal fun loadProvider(name: String): String =
    checkNotNull(FakeHttp::class.java.getResource("/providers/$name.js")) {
            "missing /providers/$name.js"
        }
        .readText()

internal fun makePluginJs(
    id: String,
    name: String = id.replaceFirstChar { it.uppercase() },
    version: Int = 1,
    contract: Int = 1,
    universes: List<String> = listOf("music"),
    methods: List<String> = listOf("search"),
    hosts: List<String> = listOf("$id.example"),
    description: String? = null,
    body: String = "async search() { return { items: [] }; }",
): String {
    val manifest = buildJsonObject {
        put("id", id)
        put("name", name)
        put("version", version)
        put("contract", contract)
        put("universes", JsonArray(universes.map(::JsonPrimitive)))
        put("methods", JsonArray(methods.map(::JsonPrimitive)))
        put("hosts", JsonArray(hosts.map(::JsonPrimitive)))
        if (description != null) put("description", description)
    }
        .toString()
    return "globalThis.__vehicoulePlugin = { manifest: $manifest,\n$body\n};"
}

internal data class CataloguePluginSpec(
    val id: String,
    val name: String = id.replaceFirstChar { it.uppercase() },
    val version: Int = 1,
    val contract: Int = 1,
    val universes: List<String> = listOf("music"),
    val methods: List<String> = listOf("search"),
    val hosts: List<String> = listOf("$id.example"),
    val description: String? = null,
    val file: String = "plugins/$id-v$version.js",
    val code: ByteArray =
        makePluginJs(id, name, version, contract, universes, methods, hosts, description)
            .encodeToByteArray(),
    val declaredBytes: Int = code.size,
    val declaredSha256: String = sha256Hex(code),
    val recommended: Boolean? = null,
    val serveFile: Boolean = true,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("version", version)
        put("contract", contract)
        put("universes", JsonArray(universes.map(::JsonPrimitive)))
        put("methods", JsonArray(methods.map(::JsonPrimitive)))
        put("hosts", JsonArray(hosts.map(::JsonPrimitive)))
        if (description != null) put("description", description)
        put("file", file)
        put("sha256", declaredSha256)
        put("bytes", declaredBytes)
        if (recommended != null) put("recommended", recommended)
    }
}

internal fun resolveUrl(base: String, relative: String): String {
    if (relative.startsWith("https://") || relative.startsWith("http://")) return relative
    val schemeEnd = base.indexOf("://") + 3
    val pathStart = base.indexOf('/', schemeEnd)
    val origin = if (pathStart < 0) base else base.substring(0, pathStart)
    if (relative.startsWith("/")) return "$origin$relative"
    val baseDir = if (pathStart < 0) "$base/" else base.substring(0, base.lastIndexOf('/') + 1)
    return "$baseDir$relative"
}

/** Serves a signed catalogue JSON, its `.sig`, and each plugin's file on [http]. */
internal fun serveCatalogue(
    http: FakeHttp,
    url: String,
    name: String,
    signingKey: SigningKey,
    plugins: List<CataloguePluginSpec>,
    format: Int = 1,
    fileKey: String = signingKey.publicKeyBase64,
    sigOverride: String? = null,
    serveSig: Boolean = true,
    extraPadding: String? = null,
): ByteArray {
    val json = buildJsonObject {
        put("format", format)
        put("name", name)
        put("key", fileKey)
        put("plugins", buildJsonArray { plugins.forEach { add(it.toJson()) } })
        if (extraPadding != null) put("extra", extraPadding)
    }
        .toString()
        .encodeToByteArray()
    http.routeBytes(url, json)
    if (serveSig) {
        val sig = sigOverride ?: signingKey.signBase64(json)
        http.routeText("$url.sig", sig)
    } else {
        http.routeText("$url.sig", "missing", status = 404)
    }
    for (p in plugins) {
        if (p.serveFile) {
            http.routeBytes(resolveUrl(url, p.file), p.code)
        }
    }
    return json
}

internal class TempDb {
    val folder: File = Files.createTempDirectory("vehicoule-plugins").toFile()
    val path: String = File(folder, "library.db").path
    var database: Database = Database(path)

    fun reopen(): Database {
        runBlocking { database.close() }
        database = Database(path)
        return database
    }

    fun close() {
        runBlocking { database.close() }
        folder.deleteRecursively()
    }

    /** Direct read of `plugin_version` rows: version to code text. */
    fun pluginVersions(pluginId: String): List<Pair<Int, String>> =
        SqliteDriver(path) {}
            .use { driver ->
                driver
                    .executeQuery(
                        null,
                        "SELECT version, code FROM plugin_version WHERE plugin_id = ? ORDER BY version",
                        { cursor ->
                            val out = mutableListOf<Pair<Int, String>>()
                            while (cursor.next().value) {
                                val v = checkNotNull(cursor.getLong(0)).toInt()
                                val bytes = checkNotNull(cursor.getBytes(1))
                                out += v to bytes.decodeToString()
                            }
                            QueryResult.Value(out)
                        },
                        1,
                    ) {
                        bindString(0, pluginId)
                    }
                    .value
            }

    fun setActiveVersion(pluginId: String, version: Int) {
        SqliteDriver(path) {}
            .use { driver ->
                driver.execute(null, "UPDATE plugin SET version = ? WHERE id = ?", 2) {
                    bindLong(0, version.toLong())
                    bindString(1, pluginId)
                }
            }
    }

    fun countRows(table: String, where: String = "1=1"): Long =
        SqliteDriver(path) {}
            .use { driver ->
                driver
                    .executeQuery(
                        null,
                        "SELECT COUNT(*) FROM $table WHERE $where",
                        { cursor ->
                            QueryResult.Value(
                                if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L,
                            )
                        },
                        0,
                    )
                    .value
            }
}

internal suspend fun <T> StateFlow<T>.await(
    timeoutMs: Long = 5_000,
    predicate: (T) -> Boolean,
): T = withTimeout(timeoutMs) { first(predicate) }

internal fun Request.headerIgnoreCase(name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

internal suspend fun TempDb.withPlugins(
    http: FakeHttp,
    ours: OurCatalogue? = null,
    block: suspend (LocalPlugins, PluginRunner) -> Unit,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
        val runner = PluginRunner(http, { Locale("en", "US") })
        val plugins = LocalPlugins(database, http, runner, JvmSignatures, ours, scope)
        block(plugins, runner)
    } finally {
        scope.cancel()
    }
}
