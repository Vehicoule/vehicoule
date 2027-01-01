package org.vehicoule.app.demo

import kotlinx.coroutines.flow.MutableStateFlow
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupPlugin
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Downloads
import org.vehicoule.api.Engine
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.api.Plugins
import org.vehicoule.api.Preferences
import org.vehicoule.api.Problem
import org.vehicoule.api.Settings

/**
 * The same border as the real engine, with fixed data: screens are built and tested on it. Nothing
 * is kept or sent. It starts without a playlist, unless it gets [samples].
 */
class DemoEngine(samples: Boolean = false) : Engine {
    override val downloads: Downloads = DemoDownloads(samples)
    override val library: Library = DemoLibrary(samples, downloads.states)
    override val player: Player = DemoPlayer()

    override val online: Online = DemoOnline()

    override suspend fun ready() = Unit

    override val plugins: Plugins = DemoPlugins(samples)

    override val settings =
        object : Settings {
            override val values = MutableStateFlow(Preferences())

            override suspend fun set(values: Preferences): Answer<Unit> {
                this.values.value = values
                return Answer.Ok(Unit)
            }

            override val lastBackupMs = MutableStateFlow<Long?>(null)

            /** One byte is enough for [readBackup] to know it again. */
            override suspend fun backup() = byteArrayOf(1)

            override suspend fun backupSaved() {}

            override suspend fun readBackup(file: ByteArray): Answer<BackupSummary> =
                if (file.isEmpty()) Answer.Failed(Problem.NOT_FOUND)
                else
                    Answer.Ok(
                        BackupSummary(
                            1_798_000_000_000,
                            2_431,
                            12,
                            listOf(BackupPlugin("waves", "Waves", null)),
                            listOf("https://plugins.example.org/catalogue.json"),
                        ),
                    )

            override suspend fun restore(file: ByteArray): Answer<Unit> =
                if (file.isEmpty()) Answer.Failed(Problem.NOT_FOUND) else Answer.Ok(Unit)
        }
}
