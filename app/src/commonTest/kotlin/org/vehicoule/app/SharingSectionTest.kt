package org.vehicoule.app

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupPlugin
import org.vehicoule.api.BackupSummary
import org.vehicoule.api.Creator
import org.vehicoule.api.Engine
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Problem
import org.vehicoule.api.Received
import org.vehicoule.api.Settings
import org.vehicoule.api.Shared
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.demo.DemoEngine

class SharingSectionTest {
    private val sampleTrack =
        Item(
            id = ItemId("track-1"),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = "Paper Lanterns",
            creators = listOf(Creator("Hollow Choir")),
        )
    private val sampleTrack2 =
        Item(
            id = ItemId("track-2"),
            universe = Universe.MUSIC,
            kind = Kind.TRACK,
            title = "Velvet Fog",
            creators = listOf(Creator("Hollow Choir")),
        )

    private class FakeEngine(
        private val base: DemoEngine = DemoEngine(),
        var shareResult: Answer<Shared> = Answer.Ok(Shared.Link("https://vehicoule.github.io/#1a")),
        var shareListResult: Answer<Shared> =
            Answer.Ok(Shared.File("night-mix.vehicoule", byteArrayOf(1, 2, 3))),
        var receiveResult: Answer<Received> =
            Answer.Ok(Received("Night Mix", listOf(sampleTrackDefault, sampleTrackDefault2))),
        var backupBytes: ByteArray = byteArrayOf(9, 8, 7),
        var readBackupResult: Answer<BackupSummary> =
            Answer.Ok(
                BackupSummary(
                    madeAtMs = 1_700_000_000_000L,
                    items = 42,
                    lists = 3,
                    plugins =
                        listOf(BackupPlugin("north", "North Audio", "https://example.invalid")),
                    catalogues = listOf("https://example.invalid/cat.json"),
                ),
            ),
        var restoreResult: Answer<Unit> = Answer.Ok(Unit),
    ) : Engine by base {
        var lastRestored: ByteArray? = null
        var backupsSaved = 0
        var receivedLinks = mutableListOf<String>()
        var receivedFiles = mutableListOf<ByteArray>()

        override val library: Library =
            object : Library by base.library {
                override suspend fun share(item: Item) = shareResult

                override suspend fun shareList(list: ItemId) = shareListResult

                override suspend fun receive(link: String): Answer<Received> {
                    receivedLinks += link
                    return receiveResult
                }

                override suspend fun receive(file: ByteArray): Answer<Received> {
                    receivedFiles += file
                    return receiveResult
                }
            }

        override val settings: Settings =
            object : Settings by base.settings {
                override suspend fun backup() = backupBytes

                override suspend fun backupSaved() {
                    backupsSaved++
                }

                override suspend fun readBackup(file: ByteArray) = readBackupResult

                override suspend fun restore(file: ByteArray): Answer<Unit> {
                    lastRestored = file
                    return restoreResult
                }
            }
    }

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

    @Test
    fun shareTrackAndShareListRouteLinksAndFilesThroughPickers() = runTest {
        val engine = FakeEngine()
        var sharedLink: String? = null
        var sharedFileName: String? = null
        var sharedFileBytes: ByteArray? = null
        val pick =
            Pickers(
                folder = { null },
                file = { null },
                shareLink = {
                    sharedLink = it
                    false
                },
                shareFile = { name, bytes ->
                    sharedFileName = name
                    sharedFileBytes = bytes
                },
            )
        val state = SharingState(engine, pick)

        state.shareTrack(sampleTrack)
        assertEquals("https://vehicoule.github.io/#1a", sharedLink)
        assertEquals("https://vehicoule.github.io/#1a", state.ui.value.shareStatus)

        val list = UserList(ItemId("l1"), Universe.MUSIC, "Night Mix", 2, emptyList())
        state.shareList(list)
        assertEquals("night-mix.vehicoule", sharedFileName)
        assertContentEquals(byteArrayOf(1, 2, 3), sharedFileBytes)
    }

    @Test
    fun incomingLinkShowsResultWithoutSavingOrPlayingUntilTapped() = runTest {
        val received = Received("Night Mix", listOf(sampleTrack, sampleTrack2))
        val engine = FakeEngine(receiveResult = Answer.Ok(received))
        val inbox = IncomingInbox()
        val pick = Pickers(folder = { null }, file = { null }, incoming = inbox)
        val state = SharingState(engine, pick)

        inbox.offer(Incoming.Link("vehicoule://open#1abc"))
        val pending = inbox.pending.first()!!
        state.handleIncoming(pending)

        // Displayed, acknowledged, and nothing saved or played automatically.
        assertNull(inbox.pending.first())
        assertEquals(received, state.ui.value.received)
        assertEquals(emptyList(), engine.library.lists(Universe.MUSIC).first())
        assertNull(engine.player.state.value.current)

        // Explicit taps save and play.
        state.saveReceivedAsList()
        val lists = engine.library.lists(Universe.MUSIC).first()
        assertEquals(1, lists.size)
        assertEquals("Night Mix", lists.first().title)
        assertEquals(2, lists.first().count)

        state.playReceived(1)
        assertEquals(sampleTrack2, engine.player.state.value.current?.item)
    }

    @Test
    fun backupIsDatedEvenWhenTheUserLeavesWhileItIsWritten() = runTest {
        val engine = FakeEngine()
        val written = CompletableDeferred<Boolean>()
        val pick =
            Pickers(folder = { null }, file = { null }, saveFile = { _, _ -> written.await() })
        val page = launch { SharingState(engine, pick).makeBackup() }
        yield()
        page.cancel()
        written.complete(true)
        page.join()
        assertEquals(1, engine.backupsSaved)
    }

    @Test
    fun backupSaveReadAndRestoreFlow() = runTest {
        val payload = byteArrayOf(31, -117, 8, 0)
        val engine = FakeEngine(backupBytes = payload)
        var savedName: String? = null
        var savedBytes: ByteArray? = null
        val pick =
            Pickers(
                folder = { null },
                file = { payload },
                saveFile = { name, bytes ->
                    savedName = name
                    savedBytes = bytes
                    true
                },
            )
        val state = SharingState(engine, pick)

        state.makeBackup()
        assertEquals(1, engine.backupsSaved)
        assertEquals("vehicoule-backup.json.gz", savedName)
        assertContentEquals(payload, savedBytes)

        state.readBackup()
        val summary = state.ui.value.backupSummary!!
        assertEquals(42, summary.items)
        assertEquals(3, summary.lists)
        assertEquals(1, summary.plugins.size)
        assertEquals(listOf("https://example.invalid/cat.json"), summary.catalogues)
        assertTrue(state.ui.value.hasBackupFile)

        state.restoreBackup()
        assertContentEquals(payload, engine.lastRestored)
        assertEquals("Backup restored", state.ui.value.backupStatus)
    }

    @Test
    fun aBackupThatIsNotSavedDoesNotCount() = runTest {
        val engine = FakeEngine()
        val pick = Pickers(folder = { null }, file = { null }, saveFile = { _, _ -> false })
        SharingState(engine, pick).makeBackup()
        assertEquals(0, engine.backupsSaved)
    }

    @Test
    fun aCancelledSecondPickCannotRestoreThePreviousFile() = runTest {
        val engine = FakeEngine()
        var bytes: ByteArray? = engine.backupBytes
        val pick =
            Pickers(folder = { null }, file = { error("wrong picker") }, backupFile = { bytes })
        val state = SharingState(engine, pick)
        state.readBackup()
        assertTrue(state.ui.value.hasBackupFile)
        bytes = null
        state.readBackup()
        state.restoreBackup()
        assertNull(engine.lastRestored)
        assertFalse(state.ui.value.hasBackupFile)
        assertNull(state.ui.value.backupSummary)
    }

    @Test
    fun failedReadBackupClearsPreviousSummaryAndDisablesRestore() = runTest {
        val engine = FakeEngine(readBackupResult = Answer.Failed(Problem.UNAVAILABLE))
        val pick = Pickers(folder = { null }, file = { byteArrayOf(1, 2) })
        val state = SharingState(engine, pick)

        state.readBackup()
        assertNull(state.ui.value.backupSummary)
        assertFalse(state.ui.value.hasBackupFile)
        assertTrue(state.ui.value.backupStatus.contains("UNAVAILABLE"))
    }

    companion object {
        private val sampleTrackDefault =
            Item(ItemId("t1"), Universe.MUSIC, Kind.TRACK, "Paper Lanterns")
        private val sampleTrackDefault2 =
            Item(ItemId("t2"), Universe.MUSIC, Kind.TRACK, "Velvet Fog")
    }
}
