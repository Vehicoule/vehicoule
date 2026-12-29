package org.vehicoule.tests

import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val APP = "org.vehicoule"

@RunWith(AndroidJUnit4::class)
class ReleaseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun nativeCodeWorksHere() {
        if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
            val abi =
                Regex("primaryCpuAbi=(\\S+)")
                    .find(device.executeShellCommand("dumpsys package $APP"))
            assertEquals("armeabi-v7a", abi?.groupValues?.get(1), "the code of 32-bit phones")
        }
        open()
        scrollTo(By.text("Run the checks")).click()

        val result = By.text(Pattern.compile("(OK|FAILED): .*", Pattern.DOTALL))
        device.wait(Until.gone(By.text("Not run")), 60_000)
        val results = device.findObjects(result).map { it.text }
        assertEquals(2, results.size, "$results")
        assertTrue(results.all { it.startsWith("OK") }, "$results")
    }

    private fun scrollTo(what: BySelector): UiObject2 {
        repeat(60) {
            device.findObject(what)?.let {
                return it
            }
            // Found again each time: the page may have been drawn again.
            device.findObject(By.scrollable(true)).scroll(Direction.DOWN, 0.8f)
        }
        throw AssertionError("nothing on the page matches $what")
    }

    private fun open() {
        val context = instrumentation.context
        val start = assertNotNull(context.packageManager.getLaunchIntentForPackage(APP))
        context.startActivity(start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(
            device.wait(Until.hasObject(By.pkg(APP).scrollable(true)), 30_000),
            "the app did not open",
        )
    }
}
