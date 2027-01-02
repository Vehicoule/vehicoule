package org.vehicoule.android

import androidx.media3.datasource.FileDataSource
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import org.vehicoule.engine.Http
import org.vehicoule.engine.Media
import org.vehicoule.engine.RangeReader
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

class HttpSourceTest {

    @Test
    fun schemesAndInternalUris() {
        val content = FileDataSource()
        assertIs<FileDataSource>(localSource("file") { error("Expected file") })
        assertTrue(content === localSource("content") { content })
        for (scheme in listOf("http", "https", "rtsp", "android.resource", null)) {
            assertNull(localSource(scheme) { error("Unexpected content") })
        }

        assertTrue(isAllowedRemoteScheme("https"))
        assertTrue(isAllowedRemoteScheme("http"))
        assertFalse(isAllowedRemoteScheme("file"))

        assertEquals("https", uriSchemeOf("https://example.test/track.mp3"))
        assertNull(uriSchemeOf("/storage/emulated/0/track.mp3"))
        assertEquals(42L, parseInternalLoadId(internalMediaUri(42L)))
        assertNull(parseInternalLoadId("vehicoule://other/42"))
    }

    @Test
    fun registryUnregisterCancelsAttachedReaders() {
        val started = CountDownLatch(1)
        val http = FakeHttp {
            started.countDown()
            awaitCancellation()
        }
        val registry = MediaRegistry()
        val media = Media("https://example.test/song.mp3", http = http)
        registry.register(7L, media)
        val reader = RangeReader(http, media.location, emptyMap())
        assertTrue(registry.attach(7L, reader))

        val done = CountDownLatch(1)
        var caught: Throwable? = null
        thread {
            try {
                reader.open(0L, -1L)
            } catch (t: Throwable) {
                caught = t
            } finally {
                done.countDown()
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        registry.unregister(7L)
        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertIs<InterruptedIOException>(caught)
        assertNull(registry.lookup(7L))
    }

    private class FakeHttp(private val handler: suspend (Request) -> Reply) : Http {
        override suspend fun send(request: Request): Reply = handler(request)
    }
}
