package org.vehicoule.app.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SayingTest {
    @Test
    fun onlyTheLastThingDoneIsSaid() = runTest {
        val saying = Saying()
        val answers = List(4) { async { saying.say("$it", "undo") } }
        runCurrent()
        val shown = saying.host.currentSnackbarData
        assertEquals("3", shown?.visuals?.message)
        assertTrue(answers.take(3).all { it.isCompleted && !it.await() })
        shown?.performAction()
        assertTrue(answers[3].await())
        runCurrent()
        assertEquals(null, saying.host.currentSnackbarData)
        assertFalse(answers[2].await())
    }
}
