package org.vehicoule.tests

import android.os.Build
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import java.util.regex.Pattern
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
        phone.scrollTo(By.text("Run the checks")).click()
        phone.waitGone(By.text("Not run"))
        val done = By.text(Pattern.compile("(OK|FAILED): .*", Pattern.DOTALL))
        val results = phone.all(done).map { it.text }
        assertEquals(3, results.size, "$results")
        assertTrue(results.all { it.startsWith("OK") }, "$results")
    }

    /** They are files added to the app: missing, the page closes the app. */
    @Test
    fun ourTextsAndIconsAreInTheApp() {
        phone.scrollTo(By.text("Components")).click()
        phone.find(By.text("Colours"))
    }

    @Test
    fun songsPlayInTheBackgroundUntilTheHeadsetSaysPause() {
        phone.addSongs("First", "Second")
        phone.press("Play", line = "First")
        phone.player("PLAYING, .* 1 of 2")

        phone.home()
        assertTrue(playing(), "silent in the background")
        phone.press(KeyEvent.KEYCODE_MEDIA_NEXT)
        phone.press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        phone.open()
        phone.player("PAUSED, .* 2 of 2")
        assertTrue(!playing(), "still playing")
    }

    @Test
    fun aKilledAppComesBackAtTheSameSecond() {
        phone.addSongs("First", "Second")
        phone.press("Play", line = "Second")
        phone.player("PLAYING, .* 2 of 2")
        phone.find(By.text("+30 s")).click()
        // A slow emulator took 11 s to come back up to the button.
        phone.player("PLAYING, [345]\\d / 60 s, 2 of 2")
        val before = position("PLAYING")

        phone.kill()
        phone.open()
        val after = position("PAUSED")
        assertTrue(after in before - 1..before + 2, "was at $before s, came back at $after s")
        phone.find(By.text("Play")).click()
        phone.player("PLAYING, .* 2 of 2")
    }

    @Test
    fun aFolderPickedWhileTheAppWasStoppedIsNotLost() {
        phone.addSongs("First", "Second", stopped = true)
        phone.press("Play", line = "First")
        phone.player("PLAYING, .* 1 of 2")
    }

    @Test
    fun aBackupSavedWhileTheAppWasStoppedIsWritten() {
        fun files(more: String = "") =
            phone.shell("find /sdcard/ -name vehicoule-backup* $more").lines().count { it != "" }
        val before = files()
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

    private fun position(status: String) =
        phone.player("$status, (\\d+) / 60 s, 2 of 2").groupValues[1].toInt()

    private fun playing(): Boolean {
        val ours = phone.shell("dumpsys media_session").substringAfter("package=org.vehicoule")
        return Regex("state=(PLAYING\\(3\\)|3),").find(ours.take(1_500)) != null
    }
}
