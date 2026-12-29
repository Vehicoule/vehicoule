package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemFoldersTest {
    @Test
    fun `a folder is inside another by its path, not by its first letters`() {
        assertTrue(storageContains("primary:Music", "primary:Music"))
        assertTrue(storageContains("primary:Music", "primary:Music/Jazz"))
        assertTrue(storageContains("primary:", "primary:Music"))
        assertFalse(storageContains("primary:Music", "primary:Music 2"))
        assertFalse(storageContains("primary:Music/Jazz", "primary:Music"))
        assertFalse(storageContains("primary:Music", "1A2B-3C4D:Music/Jazz"))
    }
}
