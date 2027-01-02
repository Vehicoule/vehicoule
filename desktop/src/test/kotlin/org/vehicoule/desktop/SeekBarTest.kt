package org.vehicoule.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.design.SeekBar
import org.vehicoule.design.VehicouleTheme

@OptIn(ExperimentalTestApi::class)
class SeekBarTest {
    private var position by mutableFloatStateOf(0.5f)
    private val asked = mutableListOf<Float>()

    private fun SkikoComposeUiTest.bar() = onNodeWithContentDescription("Position")

    private fun SkikoComposeUiTest.shown() =
        bar().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun `however short the way, the thumb waits where it was left`() = runSkikoComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            VehicouleTheme(false) {
                SeekBar({ position }, true, { asked += it }, "Position", said = { "at $it" })
            }
        }
        mainClock.advanceTimeBy(100)
        // Less than one part in a hundred: a second or two of a song.
        bar().performSemanticsAction(SemanticsActions.SetProgress) {
            val _ = it(0.505f)
        }
        mainClock.advanceTimeBy(300)
        assertEquals(listOf(0.505f), asked)
        assertEquals(0.505f, shown(), 0.001f)
        // The player has gone there.
        position = 0.506f
        mainClock.advanceTimeBy(300)
        assertEquals(0.506f, shown(), 0.001f)
        val said = bar().fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("at 0.506", said)
    }

    @Test
    fun `where the finger left it is only waited for once`() = runSkikoComposeUiTest {
        mainClock.autoAdvance = false
        var playing by mutableStateOf(true)
        setContent {
            VehicouleTheme(false) { SeekBar({ position }, playing, {}, "Position") }
        }
        mainClock.advanceTimeBy(100)
        bar().performSemanticsAction(SemanticsActions.SetProgress) {
            val _ = it(0.95f)
        }
        mainClock.advanceTimeBy(50)
        assertEquals(0.95f, shown(), 0.001f)
        // The player does not go there, and stops and goes on meanwhile. The wait is in real time:
        // if it began again each time, it would never end.
        val end = System.nanoTime() + 10_000_000_000
        do {
            Thread.sleep(200)
            playing = !playing
            mainClock.advanceTimeBy(50)
        } while (abs(shown() - 0.5f) > 0.001f && System.nanoTime() < end)
        assertEquals(0.5f, shown(), 0.001f)
    }
}
