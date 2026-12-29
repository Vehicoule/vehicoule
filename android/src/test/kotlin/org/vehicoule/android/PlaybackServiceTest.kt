package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

class PlaybackServiceTest {

    @Test
    fun allowsOnlyOwnAppAndTrustedControllers() {
        assertTrue(isControllerAllowed(controllerUid = 1000, myUid = 1000, isTrusted = false))
        assertTrue(isControllerAllowed(controllerUid = 2000, myUid = 1000, isTrusted = true))
        assertFalse(isControllerAllowed(controllerUid = 2000, myUid = 1000, isTrusted = false))
    }

    @Test
    fun stopsOnTaskRemovedOnlyWhenNotPlaying() {
        assertFalse(shouldStopOnTaskRemoved(Status.PLAYING))
        assertFalse(shouldStopOnTaskRemoved(Status.LOADING))
        assertTrue(shouldStopOnTaskRemoved(Status.PAUSED))
        assertTrue(shouldStopOnTaskRemoved(Status.STOPPED))
        assertTrue(shouldStopOnTaskRemoved(Status.ENDED))
    }

    @Test
    fun detectsPlayableQueue() {
        val entry =
            Entry(
                id = EntryId("e1"),
                item = Item(ItemId("i1"), Universe.MUSIC, Kind.TRACK, "Signal"),
            )
        assertFalse(hasPlayableQueue(PlayerState(), Queue()))
        assertTrue(hasPlayableQueue(PlayerState(current = entry, status = Status.PAUSED), Queue()))
        assertTrue(
            hasPlayableQueue(
                PlayerState(status = Status.ENDED),
                Queue(entries = listOf(entry), current = 0),
            ),
        )
    }
}
