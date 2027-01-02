package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackServiceTest {

    @Test
    fun aCoverThatFailsIsWaitedForAndNotForEver() = runTest {
        var asked = 0
        val cover = byteArrayOf(1)
        assertSame(cover, patiently { cover.takeIf { ++asked == 3 } })
        assertEquals(15_000, currentTime)
        asked = 0
        assertNull(
            patiently {
                asked++
                null
            },
        )
        assertEquals(12, asked)
    }

    @Test
    fun headsetStartNeedsNotificationEvenBeforePlaybackIsVisible() {
        assertTrue(
            needsNotification(
                "android.intent.action.MEDIA_BUTTON",
                starting = false,
                headset = true,
            ),
        )
        assertFalse(
            needsNotification(
                "android.intent.action.MEDIA_BUTTON",
                starting = false,
                headset = false,
            ),
        )
    }

    @Test
    fun headsetCleanupWaitsForTheEngineAndKeepsSuccessfulPlayback() = runBlocking {
        val state = MutableStateFlow(PlayerState(status = Status.PAUSED))
        var stops = 0
        for (result in listOf(Status.PAUSED, Status.PLAYING)) {
            stopIfStartFailed(
                state,
                {
                    assertEquals(if (result == Status.PAUSED) 0 else 1, stops)
                    state.value = PlayerState(status = Status.LOADING)
                    state.value = PlayerState(status = result)
                },
                { false },
            ) {
                stops++
            }
            assertEquals(1, stops)
        }
    }

    @Test
    fun allowsOnlyOwnAppAndTrustedControllers() {
        assertTrue(isControllerAllowed(controllerUid = 1000, myUid = 1000, isTrusted = false))
        assertTrue(isControllerAllowed(controllerUid = 2000, myUid = 1000, isTrusted = true))
        assertFalse(isControllerAllowed(controllerUid = 2000, myUid = 1000, isTrusted = false))
    }

    @Test
    fun stopsOnTaskRemovedOnlyWhenNotPlaying() {
        assertFalse(shouldStopOnTaskRemoved(true, Status.PLAYING))
        assertFalse(shouldStopOnTaskRemoved(true, Status.LOADING))
        assertTrue(shouldStopOnTaskRemoved(false, Status.LOADING))
        assertTrue(shouldStopOnTaskRemoved(false, Status.PLAYING))
        assertTrue(shouldStopOnTaskRemoved(true, Status.PAUSED))
        assertTrue(shouldStopOnTaskRemoved(true, Status.STOPPED))
        assertTrue(shouldStopOnTaskRemoved(true, Status.ENDED))
    }

    @Test
    fun refusedServicePausesAndDeniesPlayback() {
        var pauses = 0
        assertFalse(tryStartPlayback({ throw IllegalStateException() }) { pauses++ })
        assertFalse(tryStartPlayback({ throw SecurityException() }) { pauses++ })
        assertFalse(tryStartPlayback({ false }) { pauses++ })
        assertTrue(tryStartPlayback({ true }) { pauses++ })
        assertEquals(3, pauses)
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
