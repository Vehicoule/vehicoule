package org.vehicoule.android

import androidx.media3.common.Player as Media3Player
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status

class SessionPlayerTest {

    @Test
    fun resolvesLocalCoversAndRefusesNetworkAndTraversal() {
        val root = Files.createTempDirectory("vehicoule-covers-test").toFile()
        try {
            val coversDir = File(root, "covers").apply { mkdirs() }
            val coverFile =
                File(coversDir, "album42.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            File(root, "outside.jpg").writeBytes(byteArrayOf(4, 5, 6))

            assertEquals(
                coverFile.canonicalFile,
                resolveCoverFile(Cover("cover:album42"), coversDir),
            )
            assertNull(resolveCoverFile(Cover("cover:missing"), coversDir))
            assertNull(resolveCoverFile(Cover("https://example.test/cover.jpg"), coversDir))
            assertNull(resolveCoverFile(Cover("http://example.test/cover.jpg"), coversDir))
            assertNull(resolveCoverFile(Cover("cover:../outside"), coversDir))
            assertNull(resolveCoverFile(Cover("cover:sub/file"), coversDir))
            assertNull(resolveCoverFile(Cover("cover:"), coversDir))
            assertNull(resolveCoverFile(null, coversDir))

            assertEquals(
                coverFile.canonicalFile,
                resolveCoverFile(
                    Cover("https://example.test/large.jpg", small = "cover:album42"),
                    coversDir,
                ),
            )
            assertTrue(isFileInsideDir(coverFile, coversDir))
            assertFalse(isFileInsideDir(File(root, "outside.jpg"), coversDir))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun formatsCreators() {
        assertNull(formatCreators(emptyList()))
        assertNull(formatCreators(listOf(Creator("   "))))
        assertEquals("Ada", formatCreators(listOf(Creator("Ada"))))
        assertEquals(
            "Ada, Grace",
            formatCreators(listOf(Creator("Ada"), Creator(""), Creator("Grace"))),
        )
    }

    @Test
    fun mapsStateAndObeysEmptyPlaylistInvariants() {
        assertEquals(
            Media3Player.STATE_IDLE,
            mapPlaybackState(Status.PLAYING, hasCurrent = false, idle = true),
        )
        assertEquals(
            Media3Player.STATE_IDLE,
            mapPlaybackState(Status.LOADING, hasCurrent = false, idle = true),
        )
        assertEquals(
            Media3Player.STATE_IDLE,
            mapPlaybackState(Status.STOPPED, hasCurrent = true, idle = false),
        )
        assertEquals(
            Media3Player.STATE_BUFFERING,
            mapPlaybackState(Status.LOADING, hasCurrent = true, idle = false),
        )
        assertEquals(
            Media3Player.STATE_READY,
            mapPlaybackState(Status.PLAYING, hasCurrent = true, idle = false),
        )
        assertEquals(
            Media3Player.STATE_READY,
            mapPlaybackState(Status.PAUSED, hasCurrent = true, idle = false),
        )
        assertEquals(
            Media3Player.STATE_ENDED,
            mapPlaybackState(Status.ENDED, hasCurrent = true, idle = false),
        )

        assertTrue(mapPlayWhenReady(Status.PLAYING))
        assertTrue(mapPlayWhenReady(Status.LOADING))
        assertFalse(mapPlayWhenReady(Status.PAUSED))
        assertFalse(mapPlayWhenReady(Status.STOPPED))
        assertFalse(mapPlayWhenReady(Status.ENDED))

        assertEquals(Media3Player.REPEAT_MODE_OFF, mapRepeatMode(Repeat.OFF))
        assertEquals(Media3Player.REPEAT_MODE_ALL, mapRepeatMode(Repeat.ALL))
        assertEquals(Media3Player.REPEAT_MODE_ONE, mapRepeatMode(Repeat.ONE))
    }

    @Test
    fun nextAndPreviousOfferedWheneverQueueExistsAndNoPlaylistEditsAllowed() {
        val withQueue = availableCommandIds(hasQueue = true)
        assertTrue(Media3Player.COMMAND_PLAY_PAUSE in withQueue)
        assertTrue(Media3Player.COMMAND_SEEK_TO_NEXT in withQueue)
        assertTrue(Media3Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM in withQueue)
        assertTrue(Media3Player.COMMAND_SEEK_TO_PREVIOUS in withQueue)
        assertTrue(Media3Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM in withQueue)
        assertTrue(Media3Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM in withQueue)
        assertTrue(Media3Player.COMMAND_STOP in withQueue)
        assertFalse(Media3Player.COMMAND_SET_MEDIA_ITEM in withQueue)
        assertFalse(Media3Player.COMMAND_CHANGE_MEDIA_ITEMS in withQueue)

        val empty = availableCommandIds(hasQueue = false)
        assertFalse(Media3Player.COMMAND_SEEK_TO_NEXT in empty)
        assertFalse(Media3Player.COMMAND_SEEK_TO_PREVIOUS in empty)
    }

    @Test
    fun coldQueueStaysIdleForTheSystemToAskForRecentMetadata() {
        for (status in listOf(Status.PAUSED, Status.ENDED)) {
            assertEquals(Media3Player.STATE_IDLE, mapPlaybackState(status, true, idle = true))
        }
        assertEquals(
            Media3Player.STATE_BUFFERING,
            mapPlaybackState(Status.LOADING, true, idle = true),
        )
    }

    @Test
    fun coldPlayerCanResumeBeforeRestoration() {
        val commands = availableCommandIds(hasQueue = false)
        assertTrue(Media3Player.COMMAND_PLAY_PAUSE in commands)
        assertTrue(Media3Player.COMMAND_GET_CURRENT_MEDIA_ITEM in commands)
        assertTrue(Media3Player.COMMAND_SET_MEDIA_ITEM in commands)
        assertFalse(Media3Player.COMMAND_CHANGE_MEDIA_ITEMS in commands)
    }

    @Test
    fun playAtEndCannotSeekBeforeResume() {
        assertFalse(Media3Player.COMMAND_SEEK_TO_DEFAULT_POSITION in availableCommandIds(true))
    }

    @Test
    fun imageMimeAndSampleSizeHelpers() {
        assertTrue(isSupportedImageMimeType("image/jpeg"))
        assertTrue(isSupportedImageMimeType("IMAGE/PNG"))
        assertTrue(isSupportedImageMimeType("image/webp"))
        assertFalse(isSupportedImageMimeType("image/svg+xml"))

        assertEquals(1, computeSampleSize(512, 512, maxEdge = 1024))
        assertEquals(2, computeSampleSize(2048, 2048, maxEdge = 1024))
        assertEquals(4, computeSampleSize(4096, 1000, maxEdge = 1024))
    }
}
