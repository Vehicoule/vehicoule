package org.vehicoule.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Queue
import org.vehicoule.api.Universe
import org.vehicoule.app.lists.lasting

/** A row that is let go after the queue went on under the finger. */
class UpNextTest {
    private val entries =
        List(5) {
            Entry(EntryId("$it"), Item(ItemId("item"), Universe.MUSIC, Kind.TRACK, "Title"))
        }
    private val queue = Queue(entries, current = 1)

    private fun before(entry: Int, before: Int?) =
        assertNotNull(queue.place(entries[entry], before?.let(entries::get))).before?.value

    @Test
    fun `it goes where it was let go`() {
        assertEquals("2", before(4, 2))
        assertEquals(null, before(2, null))
    }

    @Test
    fun `nothing goes before what plays`() {
        assertEquals("2", before(4, 1))
        assertEquals("2", before(3, 0))
    }

    @Test
    fun `what plays or has played stays there`() {
        assertNull(queue.place(entries[1], entries[4]))
        assertNull(queue.place(entries[0], null))
        // Already the first one.
        assertNull(queue.place(entries[2], entries[1]))
    }

    @Test
    fun `a sum is not given when one length is unknown`() {
        fun lasts(vararg ms: Long?) = lasting(ms.map { entries[0].item.copy(durationMs = it) })
        assertEquals(5, lasts(2, 3))
        assertNull(lasts(2, null))
        assertNull(lasts())
    }

    @Test
    fun `a row that is gone moves nothing`() {
        val shorter = Queue(entries - entries[3], current = 1)
        assertNull(shorter.place(entries[3], entries[2]))
        assertNull(shorter.place(entries[4], entries[3]))
    }
}
