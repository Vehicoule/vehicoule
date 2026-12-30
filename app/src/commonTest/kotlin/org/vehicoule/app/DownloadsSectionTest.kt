package org.vehicoule.app

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

class DownloadsSectionTest {

    @Test
    fun keepsTracksBeyondTheFirstTwentyAndShowsEachOnlyOnce() {
        val saved =
            (1..25).map { Item(ItemId("item-$it"), Universe.MUSIC, Kind.TRACK, "Track $it") }
        val tracks = downloadTracks(listOf(saved.last()), saved.take(2), saved)
        assertEquals(listOf(saved.last()) + saved.dropLast(1), tracks)
    }

    @Test
    fun formatsBytesAcrossUnits() {
        assertEquals("0 B", formatBytes(-10))
        assertEquals("8589934591.9 GB", formatBytes(Long.MAX_VALUE))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1_536))
        assertEquals("5 MB", formatBytes(5L * 1_024L * 1_024L))
        assertEquals("2.5 GB", formatBytes(2_684_354_560L))
    }

    @Test
    fun formatsDownloadStatusBytesAndProblem() {
        assertEquals("Not downloaded", formatDownloadDetail(null))
        assertEquals(
            "Downloading, 512 KB / 2 MB",
            formatDownloadDetail(
                Download(
                    status = DownloadStatus.RUNNING,
                    bytes = 512L * 1_024L,
                    totalBytes = 2L * 1_024L * 1_024L,
                ),
            ),
        )
        assertEquals(
            "Paused, 1 MB, No space left",
            formatDownloadDetail(
                Download(
                    status = DownloadStatus.PAUSED,
                    bytes = 1_024L * 1_024L,
                    totalBytes = null,
                    problem = Problem.NO_SPACE,
                ),
            ),
        )
    }
}
