package org.vehicoule.app.lists

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemList
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Problem
import org.vehicoule.app.Latest
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.demo.DemoOnline

@OptIn(ExperimentalCoroutinesApi::class)
class RestTest {
    private val tracks = DemoItems.tracks

    private class Pages(private val answers: MutableList<Answer<ItemList>>) :
        Online by DemoOnline() {
        val asked = mutableListOf<Next>()

        override suspend fun more(next: Next): Answer<ItemList> {
            asked += next
            delay(50)
            return answers.removeAt(0)
        }
    }

    @Test
    fun aLongPlaylistGoesOnUntilItsEnd() = runTest {
        val online =
            Pages(
                mutableListOf(
                    Answer.Ok(ItemList(tracks.drop(2).take(2), Next("2"))),
                    Answer.Ok(ItemList(tracks.drop(3).take(2))),
                ),
            )
        val rest = Rest(online, ItemList(tracks.take(2), Next("1")), this)
        rest.more()
        // The end of the page is seen again while it is read.
        rest.more()
        advanceUntilIdle()
        assertEquals(tracks.take(4), rest.list.items)
        rest.more()
        advanceUntilIdle()
        assertEquals(tracks.take(5), rest.list.items)
        assertNull(rest.next)
        rest.more()
        advanceUntilIdle()
        assertEquals(listOf(Next("1"), Next("2")), online.asked)
    }

    @Test
    fun whatDoesNotComeIsOnlyAskedAgainOnDemand() = runTest {
        val online =
            Pages(
                mutableListOf(
                    Answer.Failed(Problem.OFFLINE),
                    Answer.Ok(ItemList(tracks.drop(2).take(1))),
                ),
            )
        val rest = Rest(online, ItemList(tracks.take(2), Next("1")), this)
        rest.more()
        advanceUntilIdle()
        assertEquals(Problem.OFFLINE, rest.stopped)
        assertFalse(rest.loading)
        rest.more()
        advanceUntilIdle()
        assertEquals(1, online.asked.size)
        rest.again()
        advanceUntilIdle()
        assertNull(rest.stopped)
        assertEquals(tracks.take(3), rest.list.items)
    }

    @Test
    fun aSourceThatTurnsInCirclesIsLeft() = runTest {
        val online =
            Pages(
                mutableListOf(
                    Answer.Ok(ItemList(tracks.take(2), Next("2"))),
                    Answer.Ok(ItemList(tracks.take(2), Next("1"))),
                ),
            )
        val rest = Rest(online, ItemList(tracks.take(2), Next("1")), this)
        repeat(3) {
            rest.more()
            advanceUntilIdle()
        }
        assertNull(rest.next)
        assertEquals(listOf(Next("1"), Next("2")), online.asked)
    }

    @Test
    fun theOneReadLongestAgoIsLostFirst() {
        val lost = mutableListOf<String>()
        val latest = Latest<Int, String>({ lost += it })
        for (i in 0..<Latest.KEPT) latest.of(i) { "$i" }
        assertEquals("0", latest.of(0) { "another" })
        latest.of(-1) { "new" }
        assertEquals(listOf("1"), lost)
        latest.clear()
        assertEquals(Latest.KEPT + 1, lost.size)
    }
}
