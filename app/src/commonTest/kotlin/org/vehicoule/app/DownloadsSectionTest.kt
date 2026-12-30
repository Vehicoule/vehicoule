package org.vehicoule.app

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Problem

class DownloadsSectionTest {

    @Test
    fun formatsBytesAcrossUnits() {
        assertEquals("0 B", formatBytes(-10))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1_536))
        assertEquals("5 MB", formatBytes(5L * 1_024L * 1_024L))
        assertEquals("2.5 GB", formatBytes(2_684_354_560L))
    }

    @Test
    fun formatsDownloadStatusBytesAndProblem() {
        assertEquals("Not downloaded", formatDownloadDetail(null))
        assertEquals(
            "RUNNING, 512 KB / 2 MB",
            formatDownloadDetail(
                Download(
                    status = DownloadStatus.RUNNING,
                    bytes = 512L * 1_024L,
                    totalBytes = 2L * 1_024L * 1_024L,
                ),
            ),
        )
        assertEquals(
            "PAUSED, 1 MB, NO_SPACE",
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
