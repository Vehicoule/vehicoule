package org.vehicoule.tests

import android.os.Build
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseTest {
    private lateinit var phone: Phone

    @Before
    fun start() {
        phone = Phone()
        phone.open()
    }

    @After
    fun alwaysResponded() {
        if (::phone.isInitialized) phone.checkAlwaysResponded()
    }

    @Test
    fun nativeCodeWorksHere() {
        if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
            val abi =
                Regex("primaryCpuAbi=(\\S+)").find(phone.shell("dumpsys package org.vehicoule"))
            assertEquals("armeabi-v7a", abi?.groupValues?.get(1), "the code of 32-bit phones")
        }
        val results = phone.check()
        assertEquals(4, results.size, "$results")
        assertTrue(results.dropLast(1).all { ": OK: " in it }, "$results")
        assertEquals("Done: passed", results.last())
    }

    @Test
    fun onlyTheComputerCanAskForTheChecks() {
        assertEquals(emptyList(), phone.checkAsAnotherApp())
    }

    /** They are files added to the app: missing, the page closes the app. */
    @Test
    fun ourTextsAreInTheApp() {
        phone.openSettings("About")
        phone.tap(By.text("Licences"))
        phone.tap(By.text("AndroidX"))
        phone.find(By.textContains("Apache License"))
    }

    @Test
    fun songsPlayInTheBackgroundUntilTheHeadsetSaysPause() {
        phone.addSongs("First", "Second")
        phone.tap(By.text("First"))
        phone.waitUntil("First", playing = true)

        phone.home()
        phone.waitUntil("First", playing = true)
        phone.press(KeyEvent.KEYCODE_MEDIA_NEXT)
        phone.press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        phone.waitUntil("Second", playing = false)
        phone.open()
        phone.openPlayer("Second")
        phone.waitUntil("Second", playing = false)
    }

    @Test
    fun aKilledAppComesBackAtTheSameSecond() {
        phone.addSongs("First", "Second")
        phone.tap(By.text("Second"))
        phone.waitUntil("Second", playing = true)
        phone.openPlayer("Second")
        phone.seekToTheMiddle()
        // A slow emulator takes seconds to find it.
        val before = phone.second("0:[345]\\d")

        phone.kill()
        phone.open()
        phone.openPlayer("Second")
        val after = phone.second()
        assertTrue(after in before - 1..before + 2, "was at $before s, came back at $after s")
        phone.pressPlay()
        phone.waitUntil("Second", playing = true)
    }

    @Test
    fun aFolderPickedWhileTheAppWasStoppedIsNotLost() {
        phone.addSongs("First", "Second", stopped = true)
        phone.tap(By.text("First"))
        phone.waitUntil("First", playing = true)
    }

    @Test
    fun aBackupSavedWhileTheAppWasStoppedIsWritten() {
        fun files(more: String = "") =
            phone.shell("find /sdcard/ -name vehicoule-backup* $more").lines().count { it != "" }
        val before = files()
        phone.openSettings("Backup")
        phone.saveBackupStopped()
        val end = System.currentTimeMillis() + 10_000
        while (files("-size 0") > 0 && System.currentTimeMillis() < end) Thread.sleep(200)
        assertEquals(0, files("-size 0"), "an empty file passes for a backup")
        assertEquals(before + 1, files())
        val read = phone.shell("find /sdcard/ -name vehicoule-backup* -exec zcat {} ;")
        assertEquals(
            before + 1,
            Regex("\"format\":1,").findAll(read).count(),
            "not all can be read",
        )
    }
}
