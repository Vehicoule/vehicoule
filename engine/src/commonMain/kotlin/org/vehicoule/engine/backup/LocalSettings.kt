package org.vehicoule.engine.backup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Preferences
import org.vehicoule.api.Settings
import org.vehicoule.api.Theme
import org.vehicoule.engine.Database
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.written

/** The settings of this device, together with backup and restore. */
internal class LocalSettings(
    private val database: Database,
    scope: CoroutineScope,
    files: OwnFiles? = null,
    now: () -> Long = { 0L },
) : Settings {
    private val backups = BackupStore(database, files, now)
    private val current = MutableStateFlow(Preferences())
    override val values: StateFlow<Preferences> = current.asStateFlow()

    init {
        scope.launch { database.watch("setting") { preferences() }.collect { current.value = it } }
    }

    override suspend fun set(values: Preferences): Answer<Unit> = written {
        database.use {
            put("theme", values.theme.name.lowercase())
            put("language", values.language)
            put("region", values.region)
            put("download_limit", values.downloadLimitBytes?.toString())
            put("download_on_mobile_data", values.downloadOnMobileData.toString())
        }
        current.value = values
    }

    override suspend fun backup(): ByteArray = withContext(Dispatchers.Default) { backups.backup() }

    override suspend fun readBackup(file: ByteArray): Answer<BackupSummary> =
        withContext(Dispatchers.Default) { backups.readBackup(file) }

    override suspend fun restore(file: ByteArray): Answer<Unit> =
        withContext(Dispatchers.Default) { backups.restore(file) }

    private fun Tables.put(name: String, value: String?) {
        if (value == null) settingQueries.deleteSetting(name)
        else settingQueries.setSetting(name, value)
    }
}

/** What the user chose, as it is written now. */
internal fun Tables.preferences(): Preferences {
    fun read(name: String) = settingQueries.setting(name).executeAsOneOrNull()
    return Preferences(
        theme = Theme.entries.firstOrNull { it.name.lowercase() == read("theme") } ?: Theme.SYSTEM,
        language = read("language"),
        region = read("region"),
        downloadLimitBytes = read("download_limit")?.toLongOrNull(),
        downloadOnMobileData = read("download_on_mobile_data") == "true",
    )
}
