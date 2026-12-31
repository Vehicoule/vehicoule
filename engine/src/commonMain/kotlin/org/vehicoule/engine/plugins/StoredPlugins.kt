package org.vehicoule.engine.plugins

import org.vehicoule.api.Ability
import org.vehicoule.api.PluginInfo
import org.vehicoule.engine.db.Tables

internal data class StoredPlugin(
    val info: PluginInfo,
    val catalogue: String?,
    val enabled: Boolean,
    val previous: Int?,
)

internal fun Tables.loadStoredPlugins(): List<StoredPlugin> =
    pluginQueries.installedPlugins().executeAsList().mapNotNull { row ->
        val manifest = parseManifest(row.manifest) ?: return@mapNotNull null
        StoredPlugin(
            info = manifest.toPluginInfo(),
            catalogue = row.catalogue,
            enabled = row.enabled != 0L,
            previous = row.previous?.toInt(),
        )
    }

/** Keeps the version that was in use, to go back to it. */
internal fun Tables.writePlugin(
    manifest: ParsedManifest,
    catalogue: String?,
    code: VerifiedPluginCode,
    sha256: String,
) {
    val id = manifest.id
    val version = manifest.version.toLong()
    val hosts = encodeHosts(manifest.hosts)
    val previous = pluginQueries.pluginRow(id).executeAsOneOrNull()?.version
    if (previous == null) {
        val position = pluginQueries.maxPosition().executeAsOne() + 1L
        pluginQueries.insertPlugin(id, version, catalogue, hosts, 1L, position)
    } else {
        pluginQueries.updatePlugin(version, hosts, id)
    }
    pluginQueries.putVersion(id, version, code.manifestJson, code.bytes, sha256)
    forgetAnswers(manifest)
    if (previous != null && previous != version) {
        pluginQueries.pruneVersionsKeepTwo(id, version, previous)
    } else {
        pluginQueries.pruneVersionsKeepLatestOther(id, version, id, version)
    }
}

/** False when there is none. The one left stays, so that an update knows it was refused. */
internal fun Tables.writePreviousVersion(id: String): Boolean {
    val before = pluginQueries.manifestBefore(id).executeAsOneOrNull() ?: return false
    val manifest = parseManifest(before.manifest) ?: return false
    pluginQueries.updatePlugin(before.version, encodeHosts(manifest.hosts), id)
    forgetAnswers(manifest)
    return true
}

/** Another version may find what this one did not. */
private fun Tables.forgetAnswers(manifest: ParsedManifest) {
    onlineQueries.forgetNotFound(manifest.id)
    onlineQueries.forgetPages(manifest.id)
    if (Ability.LYRICS in manifest.abilities) onlineQueries.forgetNoLyrics()
}
