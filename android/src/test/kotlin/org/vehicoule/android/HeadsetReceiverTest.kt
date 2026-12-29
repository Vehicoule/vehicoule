package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeadsetReceiverTest {

    @Test
    fun matchesOnlyMediaButtonAction() {
        assertTrue(isMediaButtonAction("android.intent.action.MEDIA_BUTTON"))
        assertFalse(isMediaButtonAction("android.intent.action.BOOT_COMPLETED"))
        assertFalse(isMediaButtonAction(null))
    }
}
