package org.vehicoule.app.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.lists.tenths

class OfflineTest {
    private val gigabyte = 1_000_000_000L

    @Test
    fun `each place of the slider is a limit, and the last one is none`() {
        val limits = (0..8).map(::limitAt)
        assertEquals(gigabyte, limits.first())
        assertNull(limits.last())
        assertEquals((0..8).toList(), limits.map(::placeOf))
    }

    @Test
    fun `a limit between two places is shown above, never below`() {
        assertEquals(placeOf(5 * gigabyte), placeOf(3 * gigabyte))
        assertEquals(placeOf(null), placeOf(900 * gigabyte))
    }

    @Test
    fun `a size is cut and never rounded up`() {
        assertEquals(8L to 2L, tenths(8_299_000_000, gigabyte))
        assertEquals(999L to 9L, tenths(999_999_999, 1_000_000))
        assertEquals(0L to 0L, tenths(-1, 1_000))
    }

    @Test
    fun `how far it is stays between nothing and all`() {
        fun part(bytes: Long, total: Long?) = Download(DownloadStatus.RUNNING, bytes, total).part()
        assertEquals(0f, part(10, null))
        assertEquals(0f, part(10, 0))
        assertEquals(0.5f, part(10, 20))
        assertEquals(1f, part(30, 20))
        assertEquals(0f, (null as Download?).part())
        // The size of an album is not known before its last track has begun.
        val album = Download(DownloadStatus.RUNNING, 90, done = 3, count = 12)
        assertEquals(0.25f, album.part())
    }

    @Test
    fun `a list on its way is neither a finished one nor one never asked for`() {
        fun list(id: String) = UserList(ItemId(id), Universe.MUSIC, id, 1, emptyList())
        val states =
            mapOf(
                ItemId("coming") to DownloadStatus.PAUSED,
                ItemId("there") to DownloadStatus.DONE,
            )
        val lists = listOf("coming", "there", "never").map(::list)
        assertEquals(listOf("coming"), listsOnTheWay(lists, states).map { it.title })
    }
}
