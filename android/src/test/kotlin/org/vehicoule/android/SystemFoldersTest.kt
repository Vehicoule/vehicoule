package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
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

    @Test
    fun `a directory keeps its album through a different tree grant`() {
        val child = "content://storage/tree/music%2Fdisc/document/music%2Fdisc"
        val parent = "content://storage/tree/music/document/music%2Fdisc"
        assertEquals(albumDirectory(child), albumDirectory(parent))
        assertNotEquals(albumDirectory(child), albumDirectory(parent + "2"))
        assertNotEquals(albumDirectory(child), albumDirectory(parent.replace("storage", "other")))
    }
}
