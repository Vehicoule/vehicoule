package org.vehicoule.engine

import kotlinx.coroutines.CoroutineScope
import org.vehicoule.api.Answer
import org.vehicoule.api.Downloads
import org.vehicoule.api.Engine
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.api.Settings
import org.vehicoule.engine.backup.LocalSettings
import org.vehicoule.engine.downloads.LocalDownloads
import org.vehicoule.engine.library.FileOpener
import org.vehicoule.engine.library.LocalLibrary
import org.vehicoule.engine.online.LocalOnline
import org.vehicoule.engine.online.PluginOpener
import org.vehicoule.engine.online.SourceOpener
import org.vehicoule.engine.playback.QueuePlayer
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.Signatures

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
    private val runner = PluginRunner(device.http, locale)
    private val localPlugins =
        LocalPlugins(database, device.http, runner, signatures, ours = null, scope)
    private val opener = PluginOpener(database, localPlugins, runner, device.http)
    override val library: Library = LocalLibrary(database, device.folders, scope, now)
    override val online: Online = LocalOnline(localPlugins, runner)
    override val plugins: Plugins = localPlugins
    private val transfers =
        LocalDownloads(
            database,
            device.files,
            device.network,
            library,
            online,
            opener,
            scope,
            now,
        )
    override val downloads: Downloads = transfers
    private val queue =
        QueuePlayer(
            database,
            SourceOpener(FileOpener(database, device.files, transfers::missing), opener),
            { _, _ -> Answer.Failed(Problem.UNAVAILABLE) },
            device.sound,
            scope,
            now,
        )

    override val player: Player = queue
    override val settings: Settings = LocalSettings(database, scope)

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored() = queue.restored()

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush() = queue.flush()
}
