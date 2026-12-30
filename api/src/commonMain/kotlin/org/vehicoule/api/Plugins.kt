package org.vehicoule.api

import kotlinx.coroutines.flow.StateFlow

/** Nothing here touches the network before one of its suspend functions is called. */
interface Plugins {
    /** In the user's order: the first one is asked first. */
    val installed: StateFlow<List<InstalledPlugin>>
    val catalogues: StateFlow<List<Catalogue>>

    /** What at least one enabled plugin can do. The UI hides the rest. */
    val abilities: StateFlow<Map<Universe, Set<Ability>>>

    suspend fun addCatalogue(url: String): Answer<Catalogue>

    suspend fun removeCatalogue(url: String): Answer<Unit>

    suspend fun available(): Answer<List<AvailablePlugin>>

    /** The user saw and accepted the hosts of [plugin]. */
    suspend fun install(plugin: AvailablePlugin): Answer<Unit>

    /** Reads a plugin from a file, to show it before [install]. */
    suspend fun read(file: ByteArray): Answer<AvailablePlugin>

    /** Those that ask for no new host are updated; the others wait in [InstalledPlugin.update]. */
    suspend fun update(): Answer<Unit>

    suspend fun remove(id: String): Answer<Unit>

    suspend fun enable(id: String, enabled: Boolean): Answer<Unit>

    suspend fun order(ids: List<String>): Answer<Unit>
}

enum class Ability {
    SEARCH,
    BROWSE,
    DETAILS,
    RADIO,
    OPEN,
    LYRICS,
}

data class PluginInfo(
    val id: String,
    val name: String,
    val version: Int,
    val universes: Set<Universe>,
    val abilities: Set<Ability>,
    /** Every host it may contact. */
    val hosts: List<String>,
    val description: String? = null,
)

data class AvailablePlugin(
    val info: PluginInfo,
    /** Null when it comes from a file. */
    val catalogue: String?,
    /** Ticked at first launch. */
    val recommended: Boolean = false,
)

data class InstalledPlugin(
    val info: PluginInfo,
    val enabled: Boolean,
    /** Its last start or answer failed. */
    val failing: Boolean = false,
    /** A newer one that asks for more hosts. */
    val update: AvailablePlugin? = null,
)

data class Catalogue(val url: String, val name: String, val ours: Boolean)
