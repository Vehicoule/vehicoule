package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Preferences
import org.vehicoule.api.Settings
import org.vehicoule.api.Theme
import org.vehicoule.engine.backup.LocalSettings

class SettingsTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private fun run(block: suspend (Settings) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = Database(File(folder, "library.db").path)
        withTimeout(5_000) { block(LocalSettings(database, scope)) }
        scope.coroutineContext.job.cancelAndJoin()
        database.close()
    }

    @Test
    fun `what was chosen is there after a restart, and can go back to nothing`() {
        val chosen = Preferences(Theme.DARK, "fr", "CH", 5_000_000_000, downloadOnMobileData = true)
        run { settings ->
            assertEquals(Preferences(), settings.values.value)
            settings.set(chosen)
            assertEquals(chosen, settings.values.value)
        }
        run { settings ->
            assertEquals(chosen, settings.values.first { it != Preferences() })
            settings.set(Preferences())
        }
        run { settings -> assertEquals(Preferences(), settings.values.value) }
    }
}
