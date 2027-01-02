package org.vehicoule.app.lists

import kotlin.test.Test
import kotlin.test.assertEquals
import org.vehicoule.api.Details
import org.vehicoule.api.ItemList
import org.vehicoule.api.Problem
import org.vehicoule.app.demo.DemoItems

class DetailsTest {
    private val album = DemoItems.albums.first()
    private val full = Details(album, content = ItemList(DemoItems.tracks.take(3)))
    private val fewer = Details(album, content = ItemList(DemoItems.tracks.take(1)))

    @Test
    fun what_is_there_stays_while_it_is_asked_again() {
        assertEquals(full, fewer.copy(loading = true).after(full))
        assertEquals(fewer, fewer.after(full))
    }

    @Test
    fun seen_before_then_without_network_it_says_why_there_is_no_more() {
        val again = fewer.copy(loading = true).after(full)
        val failed = fewer.copy(problem = Problem.OFFLINE).after(again)
        assertEquals(full.copy(problem = Problem.OFFLINE), failed)
    }

    @Test
    fun asked_again_after_a_failure_it_says_so_and_then_why_not() {
        val failed = full.copy(problem = Problem.OFFLINE)
        val asked = fewer.copy(loading = true).after(failed)
        assertEquals(full.copy(loading = true), asked)
        assertEquals(failed, fewer.copy(problem = Problem.OFFLINE).after(asked))
    }
}
