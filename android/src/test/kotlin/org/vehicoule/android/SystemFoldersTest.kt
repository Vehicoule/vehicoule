package org.vehicoule.android

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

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

    @Test
    fun `the day a file was made is not the year of its song`() {
        assertEquals(2004, yearOf("2004"))
        assertEquals(2004, yearOf("2004-05-06T00:00:00"))
        assertEquals(2004, yearOf("20040506"))
        assertNull(yearOf("20230415T101112.000Z"))
        assertNull(yearOf("19040101T000000.000Z"))
        for (bad in listOf("unknown", "", "0000", "15/04/2023", "3 May")) assertNull(yearOf(bad))
    }

    /** Android walks each domain from its own folder and compares whole paths. */
    @Test
    fun `nothing of the app goes to a new phone`() {
        val all =
            listOf("root", "file", "database", "sharedpref").flatMap { listOf(it, "device_$it") } +
                "external"
        fun excluded(file: String, section: String): List<String> {
            val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(file))
            val inside = rules.getElementsByTagName(section).item(0) as Element
            val found = inside.getElementsByTagName("exclude")
            return List(found.length) { (found.item(it) as Element).getAttribute("domain") }
        }
        val xml = "src/main/res/xml"
        for (section in listOf("cloud-backup", "device-transfer")) assertEquals(
            all.toSet(),
            excluded("$xml/data_extraction_rules.xml", section).toSet(),
            section,
        )
        assertEquals(all.toSet(), excluded("$xml/backup_rules.xml", "full-backup-content").toSet())
    }
}
