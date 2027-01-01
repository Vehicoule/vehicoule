package org.vehicoule.app.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Settings
import org.vehicoule.app.Pickers
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.backup_made
import org.vehicoule.app.res.not_a_backup
import org.vehicoule.app.res.restored

@OptIn(ExperimentalCoroutinesApi::class)
class BackupsTest {
    private val said = mutableListOf<StringResource>()
    private var dated = 0

    private fun TestScope.backups(
        file: ByteArray? = null,
        save: suspend (String, ByteArray) -> Boolean = { _, _ -> true },
    ) =
        Backups(
            object : Settings by DemoEngine().settings {
                override suspend fun backupSaved() {
                    dated++
                }
            },
            Pickers({ null }, { null }, backupFile = { file }, saveFile = save),
            this,
        ) {
            said += it
        }

    @Test
    fun `a backup nobody kept is not said to be made`() = runTest {
        backups { _, _ -> false }.make()
        advanceUntilIdle()
        assertEquals(emptyList(), said)
        assertEquals(0, dated)
        backups().make()
        advanceUntilIdle()
        assertEquals(listOf(Res.string.backup_made), said)
        assertEquals(1, dated)
    }

    @Test
    fun `it has its date even when the app goes away while it is written`() = runTest {
        val written = CompletableDeferred<Boolean>()
        val screens = TestScope(testScheduler)
        screens.backups { _, _ -> written.await() }.make()
        advanceUntilIdle()
        screens.cancel()
        written.complete(true)
        advanceUntilIdle()
        assertEquals(1, dated)
    }

    @Test
    fun `one window of the system at a time`() = runTest {
        var windows = 0
        val answer = CompletableDeferred<Boolean>()
        val backups = backups { _, _ ->
            windows++
            answer.await()
        }
        backups.make()
        backups.make()
        backups.read()
        advanceUntilIdle()
        assertTrue(backups.working)
        assertEquals(1, windows)
        answer.complete(true)
        advanceUntilIdle()
        assertFalse(backups.working)
    }

    @Test
    fun `a file is shown before anything is added`() = runTest {
        val backups = backups(byteArrayOf(1))
        backups.read()
        advanceUntilIdle()
        val found = assertNotNull(backups.found)
        assertEquals(emptyList(), said)
        backups.forget()
        assertNull(backups.found)
        backups.restore(found)
        advanceUntilIdle()
        assertEquals(listOf(Res.string.restored), said)
    }

    @Test
    fun `another file is said to be no backup, and no file says nothing`() = runTest {
        backups().read()
        advanceUntilIdle()
        assertEquals(emptyList(), said)
        val other = backups(ByteArray(0))
        other.read()
        advanceUntilIdle()
        assertNull(other.found)
        assertEquals(listOf(Res.string.not_a_backup), said)
    }
}
