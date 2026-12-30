package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class DiskFilesTest {
    private val folder: File = Files.createTempDirectory("vehicoule-files").toFile()
    private val files = DiskFiles(File(folder, "downloads"))

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private suspend fun put(name: String, text: String, from: Long = 0) =
        files.write(name, from).use {
            it.write(text.encodeToByteArray())
            it.sync()
        }

    private suspend fun text(name: String) = files.read(name)?.decodeToString()

    @Test
    fun `writing goes on from a place and drops what followed`() = runBlocking {
        put("a", "0123456789")
        put("a", "xy", from = 4)
        assertEquals("0123xy", text("a"))
        put("a", "new")
        assertEquals("new", text("a"))
        // A hole in the middle would be a damaged file.
        assertFailsWith<IllegalArgumentException> { put("a", "far", from = 4) }
        assertEquals(mapOf("a" to 3L), files.list())
    }

    @Test
    fun `a new name takes the place of the old file`() = runBlocking {
        put("a.part", "new")
        put("a.mp3", "old one")
        files.rename("a.part", "a.mp3")
        assertEquals(mapOf("a.mp3" to 3L), files.list())
        assertEquals("new", text("a.mp3"))
    }

    @Test
    fun `the sum is the one everybody computes`() = runBlocking {
        put("a", "abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            files.sha256("a"),
        )
    }

    @Test
    fun `what is not there is said, not thrown`() = runBlocking {
        assertEquals(emptyMap(), files.list())
        assertNull(files.read("a"))
        assertNull(files.sha256("a"))
        files.delete("a")
    }

    @Test
    fun `a name never leaves the folder`() = runBlocking {
        for (name in
            listOf(
                "../a",
                "a/b",
                "a\\b",
                "",
                ".",
                "..",
                ".hidden",
                "a\n",
                "é",
                "a:b",
            )) assertFailsWith<IllegalArgumentException>(name) { files.write(name) }
    }
}
