package org.vehicoule.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.vehicoule.app.runChecks

@RunWith(AndroidJUnit4::class)
class DeviceCheckTest {
    @Test
    fun nativeCodeWorksHere() = runBlocking {
        val app =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
        val results = mutableListOf<String>()
        assertTrue(
            runChecks(app.checks) { name, result -> results += "$name $result" },
            results.joinToString("\n"),
        )
    }
}
