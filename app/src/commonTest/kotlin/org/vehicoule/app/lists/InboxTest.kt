package org.vehicoule.app.lists

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Marks
import org.vehicoule.api.Received
import org.vehicoule.api.Universe
import org.vehicoule.app.Incoming
import org.vehicoule.app.IncomingInbox
import org.vehicoule.app.Pickers
import org.vehicoule.app.browse.Searches
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.kept
import org.vehicoule.app.res.kept_list
import org.vehicoule.app.res.link_copied
import org.vehicoule.app.res.not_a_link
import org.vehicoule.app.shell.Places

@OptIn(ExperimentalCoroutinesApi::class)
class InboxTest {
    private val engine = DemoEngine()
    private val incoming = IncomingInbox()
    private val said = mutableListOf<StringResource>()
    private val sent = mutableListOf<String>()
    private var copies = true

    private fun TestScope.actions() =
        Actions(
            engine,
            Places(),
            this,
            mutableStateOf(Marks()),
            mutableStateOf(null),
            mutableStateOf(emptySet()),
            Searches(),
            {},
            Pickers(
                { null },
                { null },
                shareLink = {
                    sent += it
                    copies
                },
                incoming = incoming,
            ),
        ) { what, _ ->
            said += what
            false
        }

    @Test
    fun `what is received is shown, and nothing is done with it`() = runTest {
        val actions = actions()
        backgroundScope.launch { actions.inbox.follow() }
        val saved = engine.library.marks.value
        incoming.offer(Incoming.Link("album"))
        runCurrent()
        assertEquals(DemoItems.albums[1], assertNotNull(actions.inbox.received).items.single())
        assertEquals(saved, engine.library.marks.value)
        assertNull(engine.player.state.value.current)
        actions.inbox.forget()
        assertNull(actions.inbox.received)
        assertNull(incoming.pending.first())
    }

    @Test
    fun `a screen that is made again shows it again, until it is closed`() = runTest {
        val before = actions()
        val following = backgroundScope.launch { before.inbox.follow() }
        incoming.offer(Incoming.Link("album"))
        runCurrent()
        following.cancel()
        val after = actions()
        val again = backgroundScope.launch { after.inbox.follow() }
        runCurrent()
        assertNotNull(after.inbox.received)
        // The same screen, in another language: it is there once.
        again.cancel()
        backgroundScope.launch { after.inbox.follow() }
        runCurrent()
        after.inbox.forget()
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertNull(after.inbox.received)
    }

    @Test
    fun `the next one waits until the one that is shown is closed`() = runTest {
        val actions = actions()
        backgroundScope.launch { actions.inbox.follow() }
        incoming.offer(Incoming.Link("album"))
        runCurrent()
        incoming.offer(Incoming.Link("list"))
        runCurrent()
        assertEquals(DemoItems.albums[1], actions.inbox.received?.items?.single())
        assertNotNull(incoming.pending.first())
        actions.inbox.forget()
        // A running app does it at each frame.
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertEquals(12, actions.inbox.received?.items?.size)
        actions.inbox.forget()
        assertNull(incoming.pending.first())
    }

    @Test
    fun `what cannot be read is said`() = runTest {
        val actions = actions()
        backgroundScope.launch { actions.inbox.follow() }
        incoming.offer(Incoming.Failed("too long"))
        runCurrent()
        assertNull(actions.inbox.received)
        assertEquals(listOf(Res.string.not_a_link), said)
        assertNull(incoming.pending.first())
    }

    @Test
    fun `a playlist is added to those of the user, and one thing to the library`() = runTest {
        val actions = actions()
        actions.keep(Received("Sunday", DemoItems.tracks.take(3)))
        // A playlist of a single track is still a playlist.
        actions.keep(Received("One", DemoItems.tracks.take(1)))
        engine.library.save(listOf(DemoItems.albums[0]), false)
        actions.keep(Received(null, listOf(DemoItems.albums[0])))
        advanceUntilIdle()
        val lists = engine.library.lists(Universe.MUSIC).first()
        assertEquals(listOf("Sunday" to 3, "One" to 1), lists.map { it.title to it.count })
        assertTrue(DemoItems.albums[0].id in engine.library.marks.value.saved)
        assertEquals(listOf(Res.string.kept_list, Res.string.kept_list, Res.string.kept), said)
    }

    @Test
    fun `a link is only said to be copied where the system shows nothing`() = runTest {
        val actions = actions()
        actions.share(DemoItems.albums[0])
        advanceUntilIdle()
        assertEquals(listOf(Res.string.link_copied), said)
        copies = false
        actions.share(DemoItems.albums[0])
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(1, said.size)
    }
}
