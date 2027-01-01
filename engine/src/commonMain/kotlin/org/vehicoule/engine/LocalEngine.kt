package org.vehicoule.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.vehicoule.api.Downloads
import org.vehicoule.api.Engine
import org.vehicoule.api.ItemId
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.api.Plugins
import org.vehicoule.api.Settings
import org.vehicoule.engine.backup.LocalSettings
import org.vehicoule.engine.downloads.LocalDownloads
import org.vehicoule.engine.downloads.readContents
import org.vehicoule.engine.library.Covers
import org.vehicoule.engine.library.FileOpener
import org.vehicoule.engine.library.LocalLibrary
import org.vehicoule.engine.online.Finder
import org.vehicoule.engine.online.LocalOnline
import org.vehicoule.engine.online.OnlineLibrary
import org.vehicoule.engine.online.Pages
import org.vehicoule.engine.online.PluginOpener
import org.vehicoule.engine.online.Rematch
import org.vehicoule.engine.online.SongLyrics
import org.vehicoule.engine.online.SourceOpener
import org.vehicoule.engine.playback.QueuePlayer
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.Signatures
import org.vehicoule.engine.sharing.Sharer

/** Puts the parts together. Everything runs in [scope], which lives as long as the app. */
class LocalEngine
internal constructor(
    database: Database,
    device: Device,
    signatures: Signatures,
    locale: () -> Locale,
    now: () -> Long,
    scope: CoroutineScope,
) : Engine {
    private val localSettings = LocalSettings(database, scope, device.backups, now)
    override val settings: Settings = localSettings
    private val chosenLocale = {
        val chosen = settings.values.value
        val system = locale()
        Locale(chosen.language ?: system.language, chosen.region ?: system.region)
    }
    private val runner = PluginRunner(device.http, chosenLocale)
    private val localPlugins =
        LocalPlugins(database, device.http, runner, signatures, ours = null, scope)
    private val finder = Finder(database, runner, now)
    private val opener = PluginOpener(localPlugins, runner, finder, device.http, now)
    private val localLibrary =
        LocalLibrary(
            database,
            device.folders,
            scope,
            OnlineLibrary(database, localPlugins, runner, finder, scope),
            Sharer(database, localPlugins, runner),
            Covers(device.covers, device.files, device.http) {
                database.read { localPlugins.enabled(this) }.flatMap { it.hosts }
            },
            now,
        )
    override val library: Library = localLibrary
    private val localOnline =
        LocalOnline(
            database,
            localPlugins,
            runner,
            finder,
            Pages(database, localPlugins, runner, chosenLocale, now),
            SongLyrics(database, localPlugins, runner, now),
            device.network.connection
                .map { it != Connection.NONE }
                .stateIn(
                    scope,
                    SharingStarted.Eagerly,
                    device.network.connection.value != Connection.NONE,
                ),
        )
    override val online: Online = localOnline
    override val plugins: Plugins = localPlugins
    private val transfers =
        LocalDownloads(
            database,
            device.files,
            device.network,
            localLibrary,
            localOnline,
            opener,
            scope,
            now,
        )
    override val downloads: Downloads = transfers
    private val queue: QueuePlayer =
        QueuePlayer(
            database,
            SourceOpener(FileOpener(database, device.files, transfers::missing), opener),
            { id, next -> localOnline.radio(inQueue(id), next) },
            { group, onPage ->
                readContents(group, localOnline, library::details, onPage = onPage)
            },
            device.sound,
            device.network.connection,
            scope,
            now,
        )
    override val player: Player = queue

    init {
        Rematch(database, localPlugins, runner, finder, device.network.connection, now).start(scope)
    }

    private fun inQueue(id: ItemId) =
        queue.queue.value.entries.firstOrNull { it.item.id == id }?.item

    override suspend fun ready() {
        localSettings.ready()
        localPlugins.ready()
        localLibrary.ready()
        restored()
    }

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored() = queue.restored()

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush() = queue.flush()
}
