package org.vehicoule.api

import kotlinx.coroutines.flow.StateFlow

interface Settings {
    val values: StateFlow<Preferences>

    suspend fun set(values: Preferences): Answer<Unit>

    /** When the last [backup] of this device was saved. Null: never. */
    val lastBackupMs: StateFlow<Long?>

    /** The library, the list of plugins and the catalogues. Not these [values]. */
    suspend fun backup(): ByteArray

    /** The file of the last [backup] is written where the user wanted it. */
    suspend fun backupSaved()

    /** To show it before asking. */
    suspend fun readBackup(file: ByteArray): Answer<BackupSummary>

    /** Keeps a copy of the current state first. Adds, never erases, and installs no plugin. */
    suspend fun restore(file: ByteArray): Answer<Unit>
}

data class Preferences(
    val theme: Theme = Theme.SYSTEM,
    /** Null follows the device. */
    val language: String? = null,
    val region: String? = null,
    /** Null: no limit. */
    val downloadLimitBytes: Long? = null,
    val downloadOnMobileData: Boolean = false,
    /** The first launch was seen. */
    val welcomed: Boolean = false,
    /** Where the user was. */
    val universe: Universe = Universe.MUSIC,
    val sidebarFolded: Boolean = false,
    val playerFolded: Boolean = false,
    val lyricsSize: TextSize = TextSize.MEDIUM,
    /** Last searches, the newest first. */
    val searches: List<String> = emptyList(),
)

enum class Theme {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class TextSize {
    SMALL,
    MEDIUM,
    LARGE,
}

data class BackupSummary(
    val madeAtMs: Long,
    val items: Int,
    val lists: Int,
    /** What was installed then, for the user to install again. */
    val plugins: List<BackupPlugin> = emptyList(),
    /** Addresses the user may add again. */
    val catalogues: List<String> = emptyList(),
)

data class BackupPlugin(
    val id: String,
    val name: String,
    /** Null when it came from a file. */
    val catalogue: String?,
)
