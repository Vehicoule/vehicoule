package org.vehicoule.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.app.demo.DemoEngine

class DemoEngineTest {
    private val engine = DemoEngine()

    @Test
    fun likesShowOnTheirShelf() = runTest {
        val track =
            engine.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().first()
        engine.library.like(track, true)
        assertEquals(listOf(track), engine.library.shelf(Shelf.LIKED, Universe.MUSIC).first())
    }

    @Test
    fun removingTheCurrentTrackMovesToTheNext() = runTest {
        val tracks =
            engine.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().take(3)
        engine.player.play(tracks, 1)
        engine.player.remove(engine.player.state.value.current!!.id)
        assertEquals(tracks[2], engine.player.state.value.current?.item)
        engine.player.remove(engine.player.state.value.current!!.id)
        assertEquals(Status.STOPPED, engine.player.state.value.status)
        assertTrue(engine.player.queue.value.entries.map { it.item } == tracks.take(1))
    }
}
