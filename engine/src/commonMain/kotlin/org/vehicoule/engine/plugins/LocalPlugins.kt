package org.vehicoule.engine.plugins

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.Plugins
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.Http

/** The catalogue that comes with the app, with its Ed25519 public key in base64. */
internal class OurCatalogue(val url: String, val name: String, val publicKey: String)

/** Ed25519, strict: refuses a malformed key or signature instead of throwing. */
internal fun interface Signatures {
    fun isValid(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean
}

/** What is installed, and where it came from. */
internal class LocalPlugins(
    private val database: Database,
    private val http: Http,
    private val runner: PluginRunner,
    private val signatures: Signatures,
    private val ours: OurCatalogue?,
    private val scope: CoroutineScope,
) : Plugins {
    override val installed: StateFlow<List<InstalledPlugin>>
        get() = TODO()

    override val catalogues: StateFlow<List<Catalogue>>
        get() = TODO()

    override val abilities: StateFlow<Map<Universe, Set<Ability>>>
        get() = TODO()

    /** Those that are enabled and can do this, in the user's order. */
    suspend fun able(universe: Universe, ability: Ability): List<Plugin> = TODO()

    /** Null when it is not installed or not enabled. */
    suspend fun plugin(id: String): Plugin? = TODO()

    override suspend fun addCatalogue(url: String): Answer<Catalogue> = TODO()

    override suspend fun removeCatalogue(url: String): Unit = TODO()

    override suspend fun available(): Answer<List<AvailablePlugin>> = TODO()

    override suspend fun install(plugin: AvailablePlugin): Answer<Unit> = TODO()

    override suspend fun read(file: ByteArray): Answer<AvailablePlugin> = TODO()

    override suspend fun update(): Answer<Unit> = TODO()

    override suspend fun remove(id: String): Unit = TODO()

    override suspend fun enable(id: String, enabled: Boolean): Unit = TODO()

    override suspend fun order(ids: List<String>): Unit = TODO()
}
