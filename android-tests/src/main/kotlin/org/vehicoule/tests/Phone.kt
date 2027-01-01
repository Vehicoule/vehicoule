package org.vehicoule.tests

import android.content.Intent
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val APP = "org.vehicoule"
private const val CHECKS = ".android.CheckReceiver"
private const val FOLDER = "VehicouleCheck"
private const val WAIT_MS = 30_000L

/** The release app as a person uses it: by what the screen says. */
internal class Phone {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    init {
        // The tests start from an empty app: they would erase a real library.
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "only on an emulator" }
        // On a slow emulator the home screen stops responding, again and again, and the message
        // about it hides everything. Without it, Android closes what does not respond. Older ones
        // would not say when it was our app.
        if (Build.VERSION.SDK_INT >= 30) shell("settings put global hide_error_dialogs 1")
        // Up to a second after an app is cleared, Android closes what was in its window. Started
        // again by then, the new one goes, as soon as another app covers it.
        kill()
        shell("pm clear $APP")
        shell("rm -rf /sdcard/Music/$FOLDER")
    }

    fun shell(command: String): String = device.executeShellCommand(command)

    /** Opens the app on its test page, which its settings lead to. */
    fun open() {
        val context = instrumentation.context
        val start = assertNotNull(context.packageManager.getLaunchIntentForPackage(APP))
        start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // An empty page does not scroll, and the picture of the start says nothing.
        val app = By.pkg(APP).text(Pattern.compile("(?s).+"))
        context.startActivity(start)
        // A phone in the middle of its very first start can close what it just opened.
        if (waitFor(app) == null) context.startActivity(start)
        find(app)
        // Nothing there when the app was only behind: it is still on the test page.
        if (device.wait(Until.hasObject(By.desc("Settings")), 2_000) || welcomed()) {
            // Just after the start of the emulator, a tap can come before the app is shown, and be
            // lost.
            for (i in 1..5) {
                welcomed()
                device.findObject(By.desc("Settings"))?.click()
                if (device.wait(Until.hasObject(By.text("Appearance")), 5_000)) break
            }
            // The last row: under the edge of a small phone once something plays.
            scrollTo(By.text("Test page")).click()
            waitGone(By.text("Test page"))
        }
    }

    /** The first launch is over everything else, a moment after the app is there. */
    private fun welcomed(): Boolean {
        val later = device.findObject(By.text("Later")) ?: return false
        later.click()
        return device.wait(Until.hasObject(By.desc("Settings")), 5_000)
    }

    fun home() {
        device.pressHome()
        device.wait(Until.gone(By.pkg(APP)), WAIT_MS)
    }

    /** The system stops the app at once, without a chance to save. */
    fun kill() = shell("am force-stop $APP")

    fun press(key: Int) = device.pressKeyCode(key)

    fun find(what: BySelector): UiObject2 = waitFor(what) ?: throw missing(what)

    private fun waitFor(what: BySelector): UiObject2? {
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end) {
            device.wait(Until.findObject(what), 3_000)?.let {
                return it
            }
            // It may be there since before the tests, and again later. When it is about our app,
            // the test has to fail.
            val slow = By.text(Pattern.compile("(?!Vehicoule ).+ isn.t responding"))
            try {
                if (device.hasObject(slow)) device.findObject(By.text("Wait"))?.click()
            } catch (_: StaleObjectException) {}
        }
        return null
    }

    /** Found again when its page was drawn again in between. */
    private fun tap(what: BySelector) {
        repeat(5) {
            try {
                return find(what).click()
            } catch (_: StaleObjectException) {}
        }
        throw missing(what)
    }

    /** No message says it on the screen. From Android 11. */
    fun checkAlwaysResponded() {
        val stops = shell("dumpsys activity exit-info $APP")
        assertTrue("(ANR)" !in stops, "the app did not respond: $stops")
    }

    private fun missing(what: BySelector): AssertionError {
        val texts = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { it.text }
        // Why Android stopped the app, if it did: the log does not always say it. From Android 11.
        val stops =
            shell("dumpsys activity exit-info $APP")
                .lines()
                .map { it.trim() }
                .filter {
                    "reason=" in it || "timestamp=" in it
                }
        return AssertionError(
            "$what is not on the screen, which says $texts; the app was stopped: ${stops.take(6)}",
        )
    }

    /** What the player line says, once it says what is expected. */
    fun player(pattern: String): MatchResult {
        scrollTo(By.text("Player"), Direction.UP)
        return checkNotNull(
            Regex(pattern).matchEntire(find(By.text(Pattern.compile(pattern))).text),
        )
    }

    /** What the app says of itself, asked as the computer does. */
    fun check(): List<String> {
        val run = "${System.nanoTime()}"
        shell("am broadcast -n $APP/$CHECKS -a check --es run $run")
        val end = System.currentTimeMillis() + 60_000
        while (true) {
            val said = said(run)
            if (said.any { it.startsWith("Done: ") }) return said
            check(System.currentTimeMillis() < end) { "the checks did not end: $said" }
            Thread.sleep(500)
        }
    }

    /** The same from another app: what ours answered, once it had the time to. */
    fun checkAsAnotherApp(): List<String> {
        val run = "${System.nanoTime()}"
        val asked = Intent("check").setClassName(APP, "$APP$CHECKS").putExtra("run", run)
        instrumentation.context.sendBroadcast(asked)
        // Asked after it, and done: the other one would have started by now.
        check()
        return said(run)
    }

    private fun said(run: String): List<String> =
        shell("logcat -d -v raw -s VehicouleCheck:I")
            .lines()
            .filter { it.startsWith("$run ") }
            .map { it.removePrefix("$run ") }

    fun all(what: BySelector): List<UiObject2> = device.findObjects(what)

    fun waitGone(what: BySelector) =
        assertTrue(device.wait(Until.gone(what), 60_000), "still $what")

    fun scrollTo(what: BySelector, direction: Direction = Direction.DOWN): UiObject2 {
        repeat(60) {
            device.findObject(what)?.let {
                return it
            }
            // Found again each time: the page may have been drawn again.
            try {
                device.findObject(By.scrollable(true))?.scroll(direction, 0.8f)
            } catch (_: StaleObjectException) {}
        }
        throw missing(what)
    }

    /** The button of a line, since every line has the same ones. */
    fun press(button: String, line: String) {
        repeat(60) {
            // Found again each time, as in [scrollTo].
            try {
                // The same name can be in several lists, each with its own buttons.
                val names = all(By.text(line)).map { it.visibleBounds.bottom }
                val same =
                    all(By.text(button)).find { found ->
                        names.any { abs(found.visibleCenter.y - it) < 100 }
                    }
                if (same != null) return same.click()
                find(By.scrollable(true)).scroll(Direction.DOWN, 0.3f)
            } catch (_: StaleObjectException) {}
        }
        throw missing(By.text(button))
    }

    /**
     * Puts silent songs of a minute in a folder, and picks it as a person does. [stopped]: Android
     * takes the memory of the app back while the picker is in front.
     */
    fun addSongs(vararg names: String, stopped: Boolean = false) {
        val shared = "/sdcard/Music/$FOLDER"
        shell("mkdir -p $shared")
        val here = File(instrumentation.context.getExternalFilesDir(null), "song.wav")
        here.writeBytes(silence(seconds = 60))
        for (name in names) shell("cp $here $shared/$name.wav")
        val copied = shell("ls $shared")
        check(names.all { "$it.wav" in copied }) { "the emulator's storage was not ready: $copied" }

        find(By.text("Add a folder")).click()
        find(By.pkg(Pattern.compile(".*documentsui")))
        find(By.text(FOLDER))
        if (stopped) takeMemoryBack()
        tap(By.text(FOLDER))
        // "Use this folder", then "Allow" where Android asks again.
        val confirm = By.res("android:id/button1").enabled(true)
        repeat(5) {
            if (device.wait(Until.hasObject(By.text("Add a folder")), 2_000)) return@repeat
            device.findObject(confirm)?.click()
        }
        find(By.text(Pattern.compile("READY, ${names.size} files")))
    }

    /** Presses "Make backup" and "Save", the app being stopped in between. */
    fun saveBackupStopped() {
        scrollTo(By.text("Make backup")).click()
        find(By.pkg(Pattern.compile(".*documentsui")))
        val save = By.res("android:id/button1").enabled(true)
        find(save)
        takeMemoryBack()
        tap(save)
        find(By.pkg(APP))
    }

    /** Android stops the app, which is behind another one. */
    private fun takeMemoryBack() {
        val end = System.currentTimeMillis() + WAIT_MS
        while (shell("pidof $APP").isNotBlank()) {
            assertTrue(System.currentTimeMillis() < end, "the app is still there")
            shell("am kill $APP")
            Thread.sleep(500)
        }
    }

    private fun silence(seconds: Int): ByteArray {
        val rate = 8_000
        val size = rate * seconds
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate).putShort(1).putShort(8)
        header.put("data".toByteArray()).putInt(size)
        // Eight-bit silence is the middle, not zero.
        return header.array() + ByteArray(size) { 0x80.toByte() }
    }
}
