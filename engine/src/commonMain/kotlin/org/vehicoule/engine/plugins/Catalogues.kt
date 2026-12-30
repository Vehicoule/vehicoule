package org.vehicoule.engine.plugins

import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.PluginInfo
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Request
import org.vehicoule.engine.sha256

internal const val MAX_CATALOGUE_BYTES = 1 * 1024 * 1024
internal const val MAX_PLUGIN_BYTES = 2 * 1024 * 1024
private const val MAX_SIG_BYTES = 1024
private const val ED25519_KEY_BYTES = 32
private const val ED25519_SIG_BYTES = 64
private const val SUPPORTED_CONTRACT = 1

private val PLUGIN_ID_REGEX = Regex("^[a-z0-9-]{1,40}$")
private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

internal data class ParsedManifest(
    val id: String,
    val name: String,
    val version: Int,
    val contract: Int,
    val universes: Set<Universe>,
    val abilities: Set<Ability>,
    val hosts: List<String>,
    val description: String?,
) {
    fun toPluginInfo(): PluginInfo =
        PluginInfo(
            id = id,
            name = name,
            version = version,
            universes = universes,
            abilities = abilities,
            hosts = hosts,
            description = description,
        )
}

internal data class CatalogueEntry(
    val manifest: ParsedManifest,
    val fileUrl: String,
    val sha256: String,
    val bytes: Int,
    val recommended: Boolean,
) {
    fun toAvailable(catalogueUrl: String): AvailablePlugin =
        AvailablePlugin(
            info = manifest.toPluginInfo(),
            catalogue = catalogueUrl,
            recommended = recommended,
        )
}

internal data class VerifiedCatalogue(
    val url: String,
    val name: String,
    val publicKeyBase64: String,
    val entries: List<CatalogueEntry>,
)

internal suspend fun fetchCatalogue(
    http: Http,
    signatures: Signatures,
    url: String,
    pinnedKeyBase64: String?,
): Answer<VerifiedCatalogue> {
    val host = hostOfHttpsUrl(url) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val guarded = GuardedHttp(http, listOf(host))

    val catalogueBytes =
        when (
            val res =
                downloadBytes(guarded, url, MAX_CATALOGUE_BYTES, missingIsPluginFailed = false)
        ) {
            is Answer.Ok -> res.value
            is Answer.Failed -> return res
        }
    val sigBytesRaw =
        when (
            val res =
                downloadBytes(guarded, "$url.sig", MAX_SIG_BYTES, missingIsPluginFailed = true)
        ) {
            is Answer.Ok -> res.value
            is Answer.Failed -> return res
        }

    val sigBytes =
        decodeBase64(sigBytesRaw.decodeToString(), ED25519_SIG_BYTES)
            ?: return Answer.Failed(Problem.PLUGIN_FAILED)

    val root =
        runCatching {
            Json.parseToJsonElement(
                catalogueBytes.decodeToString(throwOnInvalidSequence = true),
            )
        }
            .getOrNull() as? JsonObject ?: return Answer.Failed(Problem.PLUGIN_FAILED)

    if (root["format"].asJsonInt() != 1) return Answer.Failed(Problem.PLUGIN_FAILED)
    val name =
        root["name"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
            ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val pluginsArray = root["plugins"] as? JsonArray ?: return Answer.Failed(Problem.PLUGIN_FAILED)

    val keyBase64 =
        pinnedKeyBase64
            ?: root["key"].asJsonString()?.trim()
            ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val keyBytes =
        decodeBase64(keyBase64, ED25519_KEY_BYTES) ?: return Answer.Failed(Problem.PLUGIN_FAILED)

    if (!signatures.isValid(keyBytes, catalogueBytes, sigBytes)) {
        return Answer.Failed(Problem.PLUGIN_FAILED)
    }

    val entries = pluginsArray.mapNotNull { parseCatalogueEntry(it, url, host) }
    return Answer.Ok(
        VerifiedCatalogue(url = url, name = name, publicKeyBase64 = keyBase64, entries = entries),
    )
}

internal suspend fun downloadBytes(
    guarded: GuardedHttp,
    url: String,
    maxBytes: Int,
    missingIsPluginFailed: Boolean,
): Answer<ByteArray> =
    try {
        withTimeoutOrNull(60_000L) {
            guarded.send(Request(url)).use { reply ->
                if (reply.status != 200) {
                    val problem =
                        when {
                            reply.status == 429 -> Problem.TOO_MANY_REQUESTS
                            reply.status !in setOf(404, 410) -> Problem.UNAVAILABLE
                            missingIsPluginFailed -> Problem.PLUGIN_FAILED
                            else -> Problem.NOT_FOUND
                        }
                    return@use Answer.Failed(problem)
                }
                val bytes =
                    readBounded(reply, maxBytes) ?: return@use Answer.Failed(Problem.PLUGIN_FAILED)
                Answer.Ok(bytes)
            }
        } ?: Answer.Failed(Problem.UNAVAILABLE)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpFailed) {
        val problem =
            when (e.reason) {
                HttpFailed.Reason.OFFLINE -> Problem.OFFLINE
                HttpFailed.Reason.TIMEOUT,
                HttpFailed.Reason.FAILED -> Problem.UNAVAILABLE
                HttpFailed.Reason.BLOCKED -> Problem.PLUGIN_FAILED
            }
        Answer.Failed(problem)
    } catch (_: Exception) {
        Answer.Failed(Problem.UNAVAILABLE)
    }

internal fun parseManifest(rawJson: String): ParsedManifest? {
    val obj =
        runCatching { Json.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject ?: return null
    return parseManifestObject(obj)
}

internal fun manifestsAgree(manifest: ParsedManifest, entry: ParsedManifest): Boolean =
    manifest.id == entry.id &&
        manifest.version == entry.version &&
        manifest.contract == SUPPORTED_CONTRACT &&
        entry.contract == SUPPORTED_CONTRACT &&
        manifest.universes == entry.universes &&
        manifest.abilities == entry.abilities &&
        manifest.hosts.map(::normalizeHostPattern).toSet() ==
            entry.hosts.map(::normalizeHostPattern).toSet()

private fun parseCatalogueEntry(
    element: kotlinx.serialization.json.JsonElement,
    catalogueUrl: String,
    catalogueHost: String,
): CatalogueEntry? {
    val obj = element as? JsonObject ?: return null
    val manifest = parseManifestObject(obj) ?: return null
    val file = obj["file"].asJsonString()?.takeIf { it.isNotEmpty() } ?: return null
    val fileUrl = resolveHttpsUrl(catalogueUrl, file) ?: return null
    if (!isAllowedHttpsUrl(fileUrl, listOf(catalogueHost))) return null
    val sha =
        obj["sha256"].asJsonString()?.takeIf { SHA256_REGEX.matches(it) }?.lowercase()
            ?: return null
    val bytes = obj["bytes"].asJsonInt()?.takeIf { it in 1..MAX_PLUGIN_BYTES } ?: return null
    val recommended = obj["recommended"].asJsonBoolean() ?: false
    return CatalogueEntry(
        manifest = manifest,
        fileUrl = fileUrl,
        sha256 = sha,
        bytes = bytes,
        recommended = recommended,
    )
}

private fun parseManifestObject(obj: JsonObject): ParsedManifest? {
    val id = obj["id"].asJsonString()?.takeIf { PLUGIN_ID_REGEX.matches(it) } ?: return null
    val name =
        obj["name"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: return null
    val version = obj["version"].asJsonInt()?.takeIf { it >= 1 } ?: return null
    val contract = obj["contract"].asJsonInt()?.takeIf { it == SUPPORTED_CONTRACT } ?: return null

    val universesArray = obj["universes"] as? JsonArray ?: return null
    if (universesArray.isEmpty()) return null
    val universes = LinkedHashSet<Universe>(universesArray.size)
    for (entry in universesArray) {
        val u = entry.asJsonString()?.let(::parseUniverse) ?: return null
        universes += u
    }

    val methodsArray = obj["methods"] as? JsonArray ?: return null
    if (methodsArray.isEmpty()) return null
    val abilities = LinkedHashSet<Ability>(methodsArray.size)
    for (entry in methodsArray) {
        val a = entry.asJsonString()?.let(::parseAbility) ?: return null
        abilities += a
    }

    val hostsArray = obj["hosts"] as? JsonArray ?: return null
    if (hostsArray.isEmpty()) return null
    val hosts = ArrayList<String>(hostsArray.size)
    for (entry in hostsArray) {
        val h = entry.asJsonString()?.takeIf(::isValidHostPattern) ?: return null
        hosts += h
    }

    val description =
        obj["description"].asJsonString()?.let(::cleanText)?.takeIf { it.isNotEmpty() }
    return ParsedManifest(
        id = id,
        name = name,
        version = version,
        contract = contract,
        universes = universes,
        abilities = abilities,
        hosts = hosts,
        description = description,
    )
}

private fun parseAbility(name: String): Ability? =
    when (name) {
        "search" -> Ability.SEARCH
        "browse" -> Ability.BROWSE
        "details" -> Ability.DETAILS
        "radio" -> Ability.RADIO
        "open" -> Ability.OPEN
        "lyrics" -> Ability.LYRICS
        else -> null
    }

internal data class VerifiedPluginCode(val bytes: ByteArray, val manifestJson: String)

internal suspend fun downloadAndVerifyPlugin(
    http: Http,
    runner: PluginRunner,
    catalogueUrl: String,
    entry: CatalogueEntry,
): Answer<VerifiedPluginCode> {
    val catHost = hostOfHttpsUrl(catalogueUrl) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    if (!isAllowedHttpsUrl(entry.fileUrl, listOf(catHost))) {
        return Answer.Failed(Problem.PLUGIN_FAILED)
    }
    val guarded = GuardedHttp(http, listOf(catHost))
    val bytes =
        when (
            val res =
                downloadBytes(
                    guarded,
                    entry.fileUrl,
                    MAX_PLUGIN_BYTES,
                    missingIsPluginFailed = false,
                )
        ) {
            is Answer.Ok -> res.value
            is Answer.Failed -> return res
        }
    if (bytes.size != entry.bytes || sha256Hex(bytes) != entry.sha256) {
        return Answer.Failed(Problem.PLUGIN_FAILED)
    }
    val code =
        runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val manifestJson = runner.manifest(code) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    val manifest = parseManifest(manifestJson) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
    if (!manifestsAgree(manifest, entry.manifest)) {
        return Answer.Failed(Problem.PLUGIN_FAILED)
    }
    return Answer.Ok(VerifiedPluginCode(bytes, manifestJson))
}

internal fun encodeHosts(hosts: List<String>): String =
    JsonArray(hosts.map(::JsonPrimitive)).toString()

internal fun decodeHosts(raw: String): List<String> =
    (runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonArray)
        ?.mapNotNull { it.asJsonString() }
        .orEmpty()

internal fun decodeBase64(text: String, expectedLength: Int): ByteArray? = runCatching {
    Base64.decode(text.trim())
}
    .getOrNull()
    ?.takeIf { it.size == expectedLength }

internal fun sha256Hex(bytes: ByteArray): String = sha256(bytes).toHexString()
