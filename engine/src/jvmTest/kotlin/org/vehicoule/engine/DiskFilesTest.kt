package org.vehicoule.engine

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    fun `cancelling the digest stops before the next read`() = runBlocking {
        var reads = 0
        launch {
            val stream =
                object : ByteArrayInputStream(ByteArray(200_000)) {
                    override fun read(buffer: ByteArray): Int {
                        reads++
                        cancel()
                        return super.read(buffer)
                    }
                }
            val _ = stream.sha256()
        }
            .join()
        assertEquals(1, reads)
    }

    @Test
    fun `a link cannot turn another file into a download`() = runBlocking {
        put("kept", "music")
        val link = File(files.location("link"))
        try {
            Files.createSymbolicLink(link.toPath(), File(files.location("kept")).toPath())
        } catch (_: java.io.IOException) {
            // Windows may refuse creating links.
            return@runBlocking
        }
        assertEquals(mapOf("kept" to 5L), files.list())
        assertNull(files.read("link"))
        assertNull(files.size("link"))
        assertNull(files.sha256("link"))
        assertFailsWith<IllegalArgumentException> { put("link", "changed") }
        assertEquals("music", text("kept"))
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
