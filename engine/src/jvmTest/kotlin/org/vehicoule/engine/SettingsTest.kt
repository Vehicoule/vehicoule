package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Preferences
import org.vehicoule.api.TextSize
import org.vehicoule.api.Theme
import org.vehicoule.api.Universe
import org.vehicoule.engine.backup.LocalSettings

class SettingsTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private fun run(block: suspend (LocalSettings) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = Database(File(folder, "library.db").path)
        withTimeout(5_000) { block(LocalSettings(database, scope, now = { 42 })) }
        scope.coroutineContext.job.cancelAndJoin()
        database.close()
    }

    @Test
    fun `what was chosen is there after a restart, and can go back to nothing`() {
        val chosen =
            Preferences(
                Theme.DARK,
                "fr",
                "CH",
                5_000_000_000,
                downloadOnMobileData = true,
                welcomed = true,
                universe = Universe.BOOKS,
                sidebarFolded = true,
                playerFolded = true,
                lyricsSize = TextSize.LARGE,
                searches = listOf("a \"quoted\" one", "été"),
            )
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

    @Test
    fun `once ready, the date of the last backup is there too`() = runBlocking {
        val database = Database(File(folder, "library.db").path)
        // It never listens to the changes.
        val stopped = CoroutineScope(Job().apply { cancel() })
        LocalSettings(database, stopped, now = { 42 }).backupSaved()
        val settings = LocalSettings(database, stopped)
        settings.ready()
        assertEquals(42, settings.lastBackupMs.value)
        database.close()
    }

    @Test
    fun `the date of the last backup is there after a restart`() {
        run { settings ->
            assertNull(settings.lastBackupMs.value)
            settings.backup()
            settings.ready()
            assertNull(settings.lastBackupMs.value, "its file may never be saved")
            settings.backupSaved()
            assertEquals(42, settings.lastBackupMs.first { it != null })
        }
        run { settings -> assertEquals(42, settings.lastBackupMs.first { it != null }) }
    }
}
