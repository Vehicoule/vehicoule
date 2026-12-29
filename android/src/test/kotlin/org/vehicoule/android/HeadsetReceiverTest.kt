package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

class HeadsetReceiverTest {

    @Test
    fun timeoutDoesNotInspectPartialQueue() = runBlocking {
        var checked = false
        assertFalse(
            canResume(10, { awaitCancellation() }) {
                checked = true
                true
            },
        )
        assertFalse(checked)
        assertTrue(canResume(1000, {}) { true })
        assertFalse(canResume(1000, {}) { false })
    }

    @Test
    fun matchesOnlyMediaButtonAction() {
        assertTrue(isMediaButtonAction("android.intent.action.MEDIA_BUTTON"))
        assertFalse(isMediaButtonAction("android.intent.action.BOOT_COMPLETED"))
        assertFalse(isMediaButtonAction(null))
    }
}
