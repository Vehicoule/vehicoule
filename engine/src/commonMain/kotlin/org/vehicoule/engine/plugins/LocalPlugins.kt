package org.vehicoule.engine.plugins

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.InstalledPlugin
import org.vehicoule.api.PluginInfo
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.Http
import org.vehicoule.engine.db.Tables

/** The catalogue that comes with the app, with its Ed25519 public key in base64. */
internal class OurCatalogue(val url: String, val name: String, val publicKey: String)

/** What is installed, and where it came from. */
internal class LocalPlugins(
    private val database: Database,
    private val http: Http,
    private val runner: PluginRunner,
    private val signatures: Signatures,
    private val ours: OurCatalogue?,
    private val scope: CoroutineScope,
) : Plugins {
    private val dbCatalogues = MutableStateFlow<List<Catalogue>>(initialCatalogues())
    private val dbPlugins = MutableStateFlow<List<StoredPlugin>>(emptyList())
    private val pendingUpdates = MutableStateFlow<Map<String, AvailablePlugin>>(emptyMap())
    private val _installed = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    private val _abilities = MutableStateFlow<Map<Universe, Set<Ability>>>(emptyMap())

    private val pluginLocksMutex = Mutex()
    private val pluginLocks = mutableMapOf<String, Mutex>()
    private val stagedMutex = Mutex()
    private val stagedFiles = ArrayDeque<StagedFile>()
    private val stateMutex = Mutex()
    private val updateMutex = Mutex()

    init {
        scope.launch {
            database.watch("catalogue") { loadCatalogues() }.collect { refreshCatalogues() }
        }
        scope.launch {
            database.watch("plugin", "plugin_version") { loadStoredPlugins() }.collect { refresh() }
        }
        scope.launch {
            combine(runner.failing, pendingUpdates) { _, _ -> Unit }.collect { publishInstalled() }
        }
    }

    override val installed: StateFlow<List<InstalledPlugin>> = _installed.asStateFlow()

    override val catalogues: StateFlow<List<Catalogue>> = dbCatalogues.asStateFlow()

    override val abilities: StateFlow<Map<Universe, Set<Ability>>> = _abilities.asStateFlow()

    /** Those that are enabled and can do this, in the user's order. */
    suspend fun able(universe: Universe, ability: Ability): List<Plugin> = database.use {
        loadStoredPlugins()
            .filter { it.enabled && universe in it.info.universes && ability in it.info.abilities }
            .mapNotNull { loadPlugin(it.info.id) }
    }

    /** What the enabled ones say about themselves, in the user's order. Reads no code. */
    fun enabled(tables: Tables): List<PluginInfo> =
        tables.loadStoredPlugins().filter { it.enabled }.map { it.info }

    /** A reorder or a change to an unrelated plugin need not restart a library scan. */
    fun openers() =
        database.watch("plugin", "plugin_version") {
            loadStoredPlugins()
                .filter { it.enabled && Ability.OPEN in it.info.abilities }
                .associate { it.info.id to runner.generation(it.info.id) }
        }

    /** Null when it is not installed or not enabled. */
    suspend fun plugin(id: String): Plugin? = database.use { loadPlugin(id) }

    private fun Tables.loadPlugin(id: String): Plugin? {
        val row = pluginQueries.pluginById(id).executeAsOneOrNull() ?: return null
        val manifest = parseManifest(row.manifest)
        if (row.enabled == 0L || manifest == null) return null
        // Of the version in use, which the user accepted when it was installed.
        return Plugin(
            row.id,
            row.code.decodeToString(),
            manifest.hosts,
            runner.generation(id),
            manifest.abilities,
        )
    }

    override suspend fun addCatalogue(url: String): Answer<Catalogue> {
        if (ours != null && url == ours.url) {
            return when (val fetched = fetchCatalogue(http, signatures, url, ours.publicKey)) {
                is Answer.Ok -> Answer.Ok(Catalogue(ours.url, ours.name, ours = true))
                is Answer.Failed -> fetched
            }
        }
        val existingKey = database.use {
            pluginQueries.catalogueByUrl(url).executeAsOneOrNull()?.public_key
        }
        val verified =
            when (val fetched = fetchCatalogue(http, signatures, url, existingKey)) {
                is Answer.Ok -> fetched.value
                is Answer.Failed -> return fetched
            }
        database.use {
            pluginQueries.putCatalogue(verified.url, verified.name, verified.publicKeyBase64)
        }
        refreshCatalogues()
        return Answer.Ok(Catalogue(verified.url, verified.name, ours = false))
    }

    override suspend fun removeCatalogue(url: String) {
        if (ours != null && url == ours.url) return
        database.use { pluginQueries.deleteCatalogue(url) }
        pendingUpdates.update { all -> all.filterValues { it.catalogue != url } }
        refreshCatalogues()
        publishInstalled()
    }

    override suspend fun available(): Answer<List<AvailablePlugin>> {
        val sources = knownCatalogues()
        if (sources.isEmpty()) return Answer.Ok(emptyList())
        val installedByCatalogue = database.use {
            pluginQueries.pluginCatalogues().executeAsList().associate { it.id to it.catalogue }
        }
        val results = coroutineScope {
            sources
                .map { source ->
                    async { fetchCatalogue(http, signatures, source.url, source.key) }
                }
                .awaitAll()
        }
        val ok = results.filterIsInstance<Answer.Ok<VerifiedCatalogue>>().map { it.value }
        if (ok.isEmpty()) {
            return results.filterIsInstance<Answer.Failed>().first()
        }
        val chosen = LinkedHashMap<String, AvailablePlugin>()
        for (catalogue in ok) for (entry in catalogue.entries) {
            val id = entry.manifest.id
            val before = chosen[id]
            val isItsOwn = installedByCatalogue[id] == catalogue.url
            if (before == null || isItsOwn && before.catalogue != catalogue.url) {
                chosen[id] = entry.toAvailable(catalogue.url)
            }
        }
        return Answer.Ok(chosen.values.toList())
    }

    override suspend fun install(plugin: AvailablePlugin): Answer<Unit> =
        withPluginLock(plugin.info.id) {
            val catalogue = plugin.catalogue
            if (catalogue == null) installFromFile(plugin)
            else installFromCatalogue(plugin, catalogue)
        }

    override suspend fun read(file: ByteArray): Answer<AvailablePlugin> {
        if (file.isEmpty() || file.size > MAX_PLUGIN_BYTES) {
            return Answer.Failed(Problem.PLUGIN_FAILED)
        }
        val bytes = file.copyOf()
        val code =
            runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
                ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val manifestJson = runner.manifest(code) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val parsed = parseManifest(manifestJson) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val available =
            AvailablePlugin(info = parsed.toPluginInfo(), catalogue = null, recommended = false)
        stagedMutex.withLock {
            stagedFiles.addLast(StagedFile(available, bytes, code, parsed))
            if (stagedFiles.size > MAX_STAGED_FILES) stagedFiles.removeFirst()
        }
        return Answer.Ok(available)
    }

    override suspend fun update(): Answer<Unit> = updateMutex.withLock { updateAll() }

    private suspend fun updateAll(): Answer<Unit> {
        val current = database.use { loadStoredPlugins() }
        val known = knownCatalogues().associateBy { it.url }
        val neededUrls = current.mapNotNull { it.catalogue }.distinct().filter { it in known }
        if (neededUrls.isEmpty()) return Answer.Ok(Unit)

        val fetched = coroutineScope {
            neededUrls
                .map { url ->
                    val source = known.getValue(url)
                    async { url to fetchCatalogue(http, signatures, source.url, source.key) }
                }
                .awaitAll()
        }
        val succeeded =
            fetched
                .mapNotNull { (url, res) -> (res as? Answer.Ok)?.let { url to it.value } }
                .toMap()
        if (succeeded.isEmpty()) {
            return fetched.map { it.second }.filterIsInstance<Answer.Failed>().first()
        }

        val results = current.mapNotNull { stored ->
            succeeded[stored.catalogue]?.let { updateOnePlugin(stored.info.id, it) }
        }
        return results.firstOrNull { it is Answer.Failed } ?: Answer.Ok(Unit)
    }

    override suspend fun remove(id: String) =
        withPluginLock(id) {
            database.use {
                pluginQueries.deletePlugin(id)
                onlineQueries.forgetNotRefused(id)
                onlineQueries.forgetPages(id)
                runner.clearState(id)
            }
            pendingUpdates.update { it - id }
            refresh()
        }

    override suspend fun enable(id: String, enabled: Boolean) {
        database.use {
            val row = pluginQueries.pluginRow(id).executeAsOneOrNull() ?: return@use
            if ((row.enabled != 0L) == enabled) return@use
            pluginQueries.setEnabled(if (enabled) 1L else 0L, id)
            if (!enabled) runner.invalidate(id)
        }
        refresh()
    }

    override suspend fun order(ids: List<String>) {
        database.use {
            val current = pluginQueries.allPluginIds().executeAsList()
            val currentSet = current.toSet()
            val first = ids.distinct().filter { it in currentSet }
            val firstSet = first.toSet()
            val finalOrder = first + current.filter { it !in firstSet }
            finalOrder.forEachIndexed { index, pluginId ->
                pluginQueries.setPosition(index.toLong(), pluginId)
            }
        }
        refresh()
    }

    private suspend fun installFromFile(plugin: AvailablePlugin): Answer<Unit> {
        val staged =
            // The very one that was read: two files can say the same about themselves.
            stagedMutex.withLock { stagedFiles.firstOrNull { it.plugin === plugin } }
                ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val existing = database.use { pluginQueries.pluginRow(plugin.info.id).executeAsOneOrNull() }
        // A file never replaces a plugin that came from a catalogue.
        if (existing != null && existing.catalogue != null) {
            return Answer.Failed(Problem.PLUGIN_FAILED)
        }
        val manifestJson =
            runner.manifest(staged.code) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val manifest = parseManifest(manifestJson) ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        if (!manifestsAgree(manifest, staged.manifest)) {
            return Answer.Failed(Problem.PLUGIN_FAILED)
        }
        return persistVersion(
            manifest = manifest,
            catalogue = null,
            code = VerifiedPluginCode(staged.bytes, manifestJson),
            sha256 = sha256Hex(staged.bytes),
        )
    }

    private suspend fun installFromCatalogue(
        plugin: AvailablePlugin,
        catalogueUrl: String,
    ): Answer<Unit> {
        val existing = database.use { pluginQueries.pluginRow(plugin.info.id).executeAsOneOrNull() }
        if (existing != null) {
            // Only the catalogue it came from may replace a plugin, and never by an older version.
            if (existing.catalogue != catalogueUrl) return Answer.Failed(Problem.PLUGIN_FAILED)
            if (plugin.info.version < existing.version) return Answer.Failed(Problem.PLUGIN_FAILED)
        }
        val source =
            knownCatalogues().firstOrNull { it.url == catalogueUrl }
                ?: return Answer.Failed(Problem.PLUGIN_FAILED)
        val verified =
            when (val res = fetchCatalogue(http, signatures, source.url, source.key)) {
                is Answer.Ok -> res.value
                is Answer.Failed -> return res
            }
        val entry =
            verified.entries.firstOrNull { it.manifest.id == plugin.info.id }
                ?: return Answer.Failed(Problem.UNAVAILABLE)
        if (existing != null && entry.manifest.version < existing.version) {
            return Answer.Failed(Problem.PLUGIN_FAILED)
        }
        if (!coversHosts(plugin.info.hosts, entry.manifest.hosts)) {
            return Answer.Failed(Problem.UNAVAILABLE)
        }
        val verifiedCode =
            when (val res = downloadAndVerifyPlugin(http, runner, verified.url, entry)) {
                is Answer.Ok -> res.value
                is Answer.Failed -> return res
            }
        return persistVersion(entry.manifest, catalogueUrl, verifiedCode, entry.sha256)
    }

    private suspend fun updateOnePlugin(id: String, catalogue: VerifiedCatalogue): Answer<Unit> =
        withPluginLock(id) {
            val existing = database.use { pluginQueries.pluginRow(id).executeAsOneOrNull() }
            if (existing?.catalogue != catalogue.url) return@withPluginLock Answer.Ok(Unit)
            val entry = catalogue.entries.firstOrNull { it.manifest.id == id }
            if (entry == null || entry.manifest.version <= existing.version) {
                pendingUpdates.update { it - id }
                publishInstalled()
                return@withPluginLock Answer.Ok(Unit)
            }
            if (!coversHosts(decodeHosts(existing.hosts), entry.manifest.hosts)) {
                pendingUpdates.update { it + (id to entry.toAvailable(catalogue.url)) }
                publishInstalled()
                return@withPluginLock Answer.Ok(Unit)
            }
            when (val code = downloadAndVerifyPlugin(http, runner, catalogue.url, entry)) {
                is Answer.Failed -> code
                is Answer.Ok ->
                    // The user may have removed the catalogue meanwhile.
                    if (knownCatalogues().none { it.url == catalogue.url }) Answer.Ok(Unit)
                    else persistVersion(entry.manifest, catalogue.url, code.value, entry.sha256)
            }
        }

    /** Once written, what follows is not cancelled: the state would say something else. */
    private suspend fun persistVersion(
        manifest: ParsedManifest,
        catalogue: String?,
        code: VerifiedPluginCode,
        sha256: String,
    ): Answer<Unit> {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            try {
                write(manifest, catalogue, code, sha256)
            } catch (_: Exception) {
                return@withContext Answer.Failed(Problem.NO_SPACE)
            }
            pendingUpdates.update { it - manifest.id }
            refresh()
            Answer.Ok(Unit)
        }
    }

    private suspend fun write(
        manifest: ParsedManifest,
        catalogue: String?,
        code: VerifiedPluginCode,
        sha256: String,
    ) {
        val id = manifest.id
        val version = manifest.version
        val hostsJson = encodeHosts(manifest.hosts)
        database.use {
            val existing = pluginQueries.pluginRow(id).executeAsOneOrNull()
            if (existing == null) {
                val nextPos = pluginQueries.maxPosition().executeAsOne() + 1L
                pluginQueries.insertPlugin(id, version.toLong(), catalogue, hostsJson, 1L, nextPos)
            } else {
                pluginQueries.updatePlugin(version.toLong(), hostsJson, id)
            }
            pluginQueries.putVersion(id, version.toLong(), code.manifestJson, code.bytes, sha256)
            onlineQueries.forgetNotFound(id)
            onlineQueries.forgetPages(id)
            if (Ability.LYRICS in manifest.abilities) onlineQueries.forgetNoLyrics()
            runner.clearState(id)
            val previous = existing?.version
            if (previous != null && previous != version.toLong()) {
                pluginQueries.pruneVersionsKeepTwo(id, version.toLong(), previous)
            } else {
                pluginQueries.pruneVersionsKeepLatestOther(
                    id,
                    version.toLong(),
                    id,
                    version.toLong(),
                )
            }
        }
    }

    private suspend fun knownCatalogues(): List<CatalogueSource> {
        val out = ArrayList<CatalogueSource>()
        ours?.let { out += CatalogueSource(it.url, it.publicKey) }
        val saved = database.use { pluginQueries.catalogues().executeAsList() }
        for (row in saved) {
            if (ours != null && row.url == ours.url) continue
            out += CatalogueSource(row.url, row.public_key)
        }
        return out
    }

    private fun initialCatalogues(): List<Catalogue> =
        ours?.let { listOf(Catalogue(it.url, it.name, ours = true)) }.orEmpty()

    private fun Tables.loadCatalogues(): List<Catalogue> {
        val out = ArrayList<Catalogue>()
        ours?.let { out += Catalogue(it.url, it.name, ours = true) }
        for (row in pluginQueries.catalogues().executeAsList()) {
            if (ours != null && row.url == ours.url) continue
            out += Catalogue(row.url, row.name, ours = false)
        }
        return out
    }

    private fun Tables.loadStoredPlugins(): List<StoredPlugin> =
        pluginQueries.installedPlugins().executeAsList().mapNotNull { row ->
            val manifest = parseManifest(row.manifest) ?: return@mapNotNull null
            StoredPlugin(
                info = manifest.toPluginInfo(),
                catalogue = row.catalogue,
                enabled = row.enabled != 0L,
            )
        }

    /** Reads and publishes under one lock, so that an older answer never replaces a newer one. */
    private suspend fun refresh() = stateMutex.withLock {
        dbPlugins.value = database.use { loadStoredPlugins() }
        publish()
    }

    private suspend fun refreshCatalogues() = stateMutex.withLock {
        dbCatalogues.value = database.use { loadCatalogues() }
    }

    private suspend fun publishInstalled() = stateMutex.withLock { publish() }

    private fun publish() {
        val failingIds = runner.failing.value
        val updates = pendingUpdates.value
        val list =
            dbPlugins.value.map { stored ->
                InstalledPlugin(
                    info = stored.info,
                    enabled = stored.enabled,
                    failing = stored.info.id in failingIds,
                    update = updates[stored.info.id],
                )
            }
        _installed.value = list
        val abilitiesMap = LinkedHashMap<Universe, MutableSet<Ability>>()
        for (item in list) {
            if (!item.enabled) continue
            for (u in item.info.universes) {
                abilitiesMap.getOrPut(u) { LinkedHashSet() }.addAll(item.info.abilities)
            }
        }
        _abilities.value = abilitiesMap.mapValues { it.value.toSet() }
    }

    private suspend fun <T> withPluginLock(id: String, block: suspend () -> T): T {
        val lock = pluginLocksMutex.withLock { pluginLocks.getOrPut(id) { Mutex() } }
        return lock.withLock { block() }
    }

    private data class CatalogueSource(val url: String, val key: String)

    private data class StoredPlugin(
        val info: PluginInfo,
        val catalogue: String?,
        val enabled: Boolean,
    )

    private class StagedFile(
        val plugin: AvailablePlugin,
        val bytes: ByteArray,
        val code: String,
        val manifest: ParsedManifest,
    )

    companion object {
        private const val MAX_STAGED_FILES = 4
    }
}
