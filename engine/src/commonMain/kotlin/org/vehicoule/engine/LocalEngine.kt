package org.vehicoule.engine

import kotlinx.coroutines.CoroutineScope
import org.vehicoule.api.Answer
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.engine.library.FileOpener
import org.vehicoule.engine.library.LocalLibrary
import org.vehicoule.engine.online.LocalOnline
import org.vehicoule.engine.online.SourceOpener
import org.vehicoule.engine.playback.QueuePlayer
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.Locale
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.plugins.Signatures

/**
 * Puts the parts together. Everything runs in [scope], which lives as long as the app. Downloads
 * and settings are not built yet, so this is not an [org.vehicoule.api.Engine].
 */
class LocalEngine
internal constructor(
    database: Database,
    device: Device,
    signatures: Signatures,
    locale: () -> Locale,
    now: () -> Long,
    scope: CoroutineScope,
) {
    private val runner = PluginRunner(device.http, locale)
    private val localPlugins =
        LocalPlugins(database, device.http, runner, signatures, ours = null, scope)
    private val queue =
        QueuePlayer(
            database,
            SourceOpener(database, FileOpener(database), localPlugins, runner, device.http),
            { _, _ -> Answer.Failed(Problem.UNAVAILABLE) },
            device.sound,
            scope,
            now,
        )

    val library: Library = LocalLibrary(database, device.folders, scope, now)
    val player: Player = queue
    val online: Online = LocalOnline(localPlugins, runner)
    val plugins: Plugins = localPlugins

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored() = queue.restored()

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush() = queue.flush()
}
