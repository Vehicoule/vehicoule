package org.vehicoule.api

import kotlinx.coroutines.flow.StateFlow

interface Settings {
    val values: StateFlow<Preferences>

    suspend fun set(values: Preferences)

    suspend fun backup(): ByteArray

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
)

enum class Theme {
    SYSTEM,
    LIGHT,
    DARK,
}

data class BackupSummary(val madeAtMs: Long, val items: Int, val lists: Int)
