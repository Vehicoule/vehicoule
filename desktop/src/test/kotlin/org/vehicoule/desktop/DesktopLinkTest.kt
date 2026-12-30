package org.vehicoule.desktop

import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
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
    fun sanitizesMacDefaultFileName() {
        assertEquals("backup.json.gz", safeMacFileName("../../backup.json.gz"))
        assertEquals("ab", safeMacFileName("a:b\n"))
        assertEquals("vehicoule-file", safeMacFileName("..."))
    }
}
