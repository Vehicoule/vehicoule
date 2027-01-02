package org.vehicoule.engine.backup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Preferences
import org.vehicoule.api.Settings
import org.vehicoule.api.TextSize
import org.vehicoule.api.Theme
import org.vehicoule.api.Universe
import org.vehicoule.engine.Database
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.unlessFull
import org.vehicoule.engine.written

/** The settings of this device, together with backup and restore. */
internal class LocalSettings(
    private val database: Database,
    scope: CoroutineScope,
    files: OwnFiles? = null,
    private val now: () -> Long = { 0L },
) : Settings {
    private val backups = BackupStore(database, files, now)
    private val current = MutableStateFlow(Preferences())
    override val values: StateFlow<Preferences> = current.asStateFlow()

    private val backedUp = MutableStateFlow<Long?>(null)
    override val lastBackupMs: StateFlow<Long?> = backedUp.asStateFlow()

    init {
        scope.launch {
            database.watch("setting") { all() }.collect(::show)
        }
    }

    private fun Tables.all() = preferences() to setting("last_backup")?.toLongOrNull()

    private fun show(all: Pair<Preferences, Long?>) {
        current.value = all.first
        backedUp.value = all.second
    }

    /** Returns once the settings were read. */
    suspend fun ready() {
        show(database.use { all() })
    }

    override suspend fun set(values: Preferences): Answer<Unit> = written {
        database.use {
            put("theme", values.theme.name.lowercase())
            put("language", values.language)
            put("region", values.region)
            put("download_limit", values.downloadLimitBytes?.toString())
            put("download_on_mobile_data", values.downloadOnMobileData.toString())
            put("welcomed", values.welcomed.toString())
            put("universe", values.universe.name.lowercase())
            put("sidebar_folded", values.sidebarFolded.toString())
            put("player_folded", values.playerFolded.toString())
            put("lyrics_size", values.lyricsSize.name.lowercase())
            put("searches", Json.encodeToString(values.searches))
        }
        current.value = values
    }

    override suspend fun backup(): ByteArray = withContext(Dispatchers.Default) { backups.backup() }

    override suspend fun backupSaved() {
        val date = now().toString()
        // Only the date is lost when the disk is full: the backup itself is elsewhere.
        unlessFull { database.use { put("last_backup", date) } }
    }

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
    return Preferences(
        theme =
            Theme.entries.firstOrNull { it.name.lowercase() == setting("theme") } ?: Theme.SYSTEM,
        language = setting("language"),
        region = setting("region"),
        downloadLimitBytes = setting("download_limit")?.toLongOrNull(),
        downloadOnMobileData = setting("download_on_mobile_data") == "true",
        welcomed = setting("welcomed") == "true",
        universe =
            Universe.entries.firstOrNull { it.name.lowercase() == setting("universe") }
                ?: Universe.MUSIC,
        sidebarFolded = setting("sidebar_folded") == "true",
        playerFolded = setting("player_folded") == "true",
        lyricsSize =
            TextSize.entries.firstOrNull { it.name.lowercase() == setting("lyrics_size") }
                ?: TextSize.MEDIUM,
        searches =
            setting("searches")
                ?.let { runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull() }
                .orEmpty(),
    )
}

private fun Tables.setting(name: String) = settingQueries.setting(name).executeAsOneOrNull()
