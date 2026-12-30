package org.vehicoule.android

import android.content.Intent
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IncomingIntentTest {
    @Test
    fun classifiesVehicouleLinksAndIgnoresOthers() {
        assertEquals(
            IntentTarget.Link("vehicoule://open#1abc"),
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "vehicoule",
                host = "open",
                rawUri = "vehicoule://open#1abc",
            ),
        )
        assertEquals(
            IntentTarget.Ignored,
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "vehicoule",
                host = "other",
                rawUri = "vehicoule://other#1abc",
            ),
        )
        assertEquals(
            IntentTarget.Ignored,
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "https",
                host = "vehicoule.github.io",
                rawUri = "https://vehicoule.github.io/#1abc",
            ),
        )
        assertEquals(
            IntentTarget.Ignored,
            classifyIntent(
                action = Intent.ACTION_MAIN,
                flags = 0,
                scheme = "vehicoule",
                host = "open",
                rawUri = "vehicoule://open#1abc",
            ),
        )
    }

    @Test
    fun ignoresHistoryRelaunchIntents() {
        assertEquals(
            IntentTarget.Ignored,
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY,
                scheme = "vehicoule",
                host = "open",
                rawUri = "vehicoule://open#1abc",
            ),
        )
    }

    @Test
    fun rejectsOversizedLink() {
        val huge = "vehicoule://open#1" + "a".repeat(200)
        assertIs<IntentTarget.Rejected>(
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "vehicoule",
                host = "open",
                rawUri = huge,
                maxBytes = 100,
            ),
        )
    }

    @Test
    fun classifiesContentAndFileSchemesAsFileUri() {
        assertIs<IntentTarget.FileUri>(
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "content",
                host = "example.provider",
                rawUri = "content://example.provider/mix.vehicoule",
            ),
        )
        assertIs<IntentTarget.FileUri>(
            classifyIntent(
                action = Intent.ACTION_VIEW,
                flags = 0,
                scheme = "file",
                host = "",
                rawUri = "file:///storage/mix.vehicoule",
            ),
        )
    }

    @Test
    fun readLimitedAllowsExactCapAndStopsEarlyOnHostileInfiniteStream() {
        val exact = ByteArray(MAX_INCOMING_BYTES) { (it % 251).toByte() }
        val ok = assertIs<LimitedRead.Ok>(readLimited(ByteArrayInputStream(exact)))
        assertContentEquals(exact, ok.bytes)

        var bytesPulled = 0
        val endless =
            object : InputStream() {
                override fun read(): Int = throw AssertionError("unexpected single-byte read")

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    bytesPulled += len
                    if (bytesPulled > MAX_INCOMING_BYTES + 16 * 1024) {
                        throw IOException("read too far on hostile stream")
                    }
                    return len
                }
            }
        assertEquals(LimitedRead.TooLarge, readLimited(endless))
        assertTrue(bytesPulled <= MAX_INCOMING_BYTES + 8 * 1024)
    }

    @Test
    fun safeShareFileNamePreventsTraversalAndWritesInsideSharedCacheFolder() {
        assertEquals("secret.vehicoule", safeShareFileName("../../secret"))
        assertEquals("shared.vehicoule", safeShareFileName("..."))
        assertEquals("Night Mix.vehicoule", safeShareFileName("Night Mix.vehicoule"))

        val cache = Files.createTempDirectory("vehicoule-share-test").toFile()
        try {
            val payload = byteArrayOf(10, 20, 30)
            val written = writeSharedFile(cache, "../escape/test", payload)
            assertEquals(
                File(cache, SHARED_CACHE_DIR).canonicalFile,
                written.parentFile?.canonicalFile,
            )
            assertEquals("test.vehicoule", written.name)
            assertContentEquals(payload, written.readBytes())
        } finally {
            cache.deleteRecursively()
        }
    }
}
