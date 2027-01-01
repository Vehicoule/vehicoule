package org.vehicoule.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class IncomingTest {
    @Test
    fun inboxAcknowledgesMonotonicallyWithoutDroppingNewerOffers() = runTest {
        val inbox = IncomingInbox()
        assertNull(inbox.pending.first())

        inbox.offer(Incoming.Link("vehicoule://open#1first"))
        val first = inbox.pending.first()!!
        assertEquals(Incoming.Link("vehicoule://open#1first"), first.value)

        inbox.offer(Incoming.Link("vehicoule://open#1second"))
        val second = inbox.pending.first()!!
        assertTrue(second.id > first.id)

        // A late acknowledgement for the first item must not clear the second.
        inbox.acknowledge(first.id)
        assertEquals(second, inbox.pending.first())

        inbox.acknowledge(second.id)
        assertNull(inbox.pending.first())

        // Opening the exact same link again produces a new id.
        inbox.offer(Incoming.Link("vehicoule://open#1second"))
        val third = inbox.pending.first()!!
        assertTrue(third.id > second.id)
    }
}
