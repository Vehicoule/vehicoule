package org.vehicoule.desktop

import java.io.File
import java.io.IOException
import java.net.URI
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.vehicoule.app.Incoming

class DesktopLinkTest {
    @Test
    fun acceptsVehicouleOpenLinksAndIgnoresOthers() {
        assertEquals(
            Incoming.Link("vehicoule://open#1abc"),
            classifyDesktopUri(URI("vehicoule://open#1abc")),
        )
        assertNull(classifyDesktopUri(URI("vehicoule://other#1abc")))
        assertNull(classifyDesktopUri(URI("https://vehicoule.github.io/#1abc")))
    }

    @Test
    fun rejectsOversizedDesktopLink() {
        val huge = URI("vehicoule://open#1" + "a".repeat(200))
        assertIs<Incoming.Failed>(classifyDesktopUri(huge, maxBytes = 100))
    }

    @Test
    fun desktopAndWebAcceptTheSameMaximumCode() {
        fun link(n: Int) = URI("vehicoule://open#1" + "a".repeat(n))
        assertIs<Incoming.Link>(classifyDesktopUri(link(4096)))
        assertIs<Incoming.Failed>(classifyDesktopUri(link(4097)))
    }

    @Test
    fun readsAFileOpenedFromTheFinder() = runTest {
        val folder = createTempDirectory("opened").toFile()
        try {
            val mix = File(folder, "Mix d'été 1.vehicoule").apply { writeBytes(byteArrayOf(1, 2)) }
            // The Mac sends three slashes and escapes, as the address of a page.
            val sent = URI("file://" + mix.toURI().rawPath)
            assertContentEquals(
                byteArrayOf(1, 2),
                assertIs<Incoming.File>(readDesktopUri(sent)).bytes,
            )
            assertIs<Incoming.Failed>(readDesktopUri(sent, maxBytes = 1))
            assertIs<Incoming.Failed>(
                readDesktopUri(File(folder, "gone.vehicoule").toURI()),
            )
            val other = File(folder, "notes.txt").apply { writeText("no") }
            assertNull(readDesktopUri(other.toURI()))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun sanitizesMacDefaultFileName() {
        assertEquals("backup.json.gz", safeMacFileName("../../backup.json.gz"))
        assertEquals("ab", safeMacFileName("a:b\n"))
        assertEquals("vehicoule-file", safeMacFileName("..."))
    }

    @Test
    fun finderCanRecognizeALongPlaylistName() {
        val name = safeMacFileName("a".repeat(80) + ".vehicoule")
        assertTrue(name.endsWith(".vehicoule"), "A shared file must keep its extension")
    }

    @Test
    fun aBackupIsReplacedWholeOrNotAtAll() {
        val folder = createTempDirectory("save").toFile()
        try {
            val file = File(folder, "backup.json.gz").apply { writeText("old") }
            replace(file, "new".toByteArray())
            assertEquals("new", file.readText())
            assertEquals(listOf(file), folder.listFiles()?.toList())
            // The move is refused, on every system.
            val full = File(folder, "full").apply { mkdirs() }
            val inside = File(full, "old").apply { writeText("old") }
            assertFailsWith<IOException> { replace(full, "other".toByteArray()) }
            assertEquals("old", inside.readText())
            assertEquals(setOf(file, full), folder.listFiles()?.toSet())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun aFileThatCannotBeTakenIsNotACancel() {
        val file = File.createTempFile("picked", null).apply { writeText("12345") }
        try {
            assertEquals(5, readPicked(file, maxBytes = 5).size)
            assertEquals(0, readPicked(file, maxBytes = 4).size)
        } finally {
            file.delete()
        }
        assertEquals(0, readPicked(file).size)
    }
}
