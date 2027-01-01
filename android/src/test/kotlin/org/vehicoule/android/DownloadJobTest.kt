package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Downloads
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences
import org.vehicoule.api.Storage
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList

class DownloadJobTest {
    private val a = ItemId("track-a")
    private val b = ItemId("track-b")
    private val list = UserList(ItemId("list"), Universe.MUSIC, "Tides", 2, emptyList())
    private val running = Download(DownloadStatus.RUNNING, 200, 1_000)
    private val waiting = Download(DownloadStatus.WAITING)
    private val wifi = Download(DownloadStatus.WAITING_FOR_WIFI, 400, 1_000)
    private val paused = Download(DownloadStatus.PAUSED)
    private val done = Download(DownloadStatus.DONE, 1_000, 1_000)
    private val active = mapOf(a to running)
    private val wifiKey = JobKey(true, false)

    @Test
    fun onlyWaitingAndRunningDownloadsKeepTheJobAlive() {
        val idle = mapOf(a to paused, b to done, list.id to Download(DownloadStatus.FAILED))
        assertTrue(idle.values.none { it.active })
        assertNull(estimatedRemainingBytes(idle))
        val rows = mapOf(a to waiting, b to wifi, list.id to paused)
        assertEquals(setOf(a, b), rows.filterValues { it.active }.keys)
        assertEquals(600L, estimatedRemainingBytes(rows))
        assertNull(estimatedRemainingBytes(mapOf(a to running.copy(totalBytes = null))))
        assertNull(estimatedRemainingBytes(mapOf(a to running.copy(bytes = 1_000))))
    }

    @Test
    fun listProgressIncludesFinishedTracksExactlyOnce() {
        fun rows(first: Download) =
            mapOf(
                a to first,
                b to running,
                list.id to Download(DownloadStatus.RUNNING, first.bytes + running.bytes, 2_000),
            )
        val before = rows(running.copy(bytes = 900))
        val after = rows(done)
        assertEquals(900L, estimatedRemainingBytes(before))
        assertEquals(800L, estimatedRemainingBytes(after))
        assertEquals(55, downloadNotification(before, listOf(list)).progressPercent)
        assertEquals(
            DownloadNotification(DownloadStatus.RUNNING, 60, "Tides"),
            downloadNotification(after, listOf(list)),
        )
    }

    @Test
    fun overlappingGroupsAreNeverSummedOrGuessedFromMatchingByteCounts() {
        val other = list.copy(id = ItemId("other"))
        val rows = mapOf(a to running, list.id to running, other.id to running)
        assertEquals(800L, estimatedRemainingBytes(rows))
        assertNull(downloadNotification(rows, listOf(list, other)).progressPercent)
        assertNull(downloadNotification(rows).progressPercent)
        assertNull(downloadNotification(mapOf(a to running, b to waiting)).progressPercent)
        assertEquals(DownloadNotification(DownloadStatus.RUNNING, 20), downloadNotification(active))
        assertEquals(
            DownloadNotification(DownloadStatus.WAITING_FOR_WIFI, 40, "Tides"),
            downloadNotification(mapOf(a to waiting, b to paused, list.id to wifi), listOf(list)),
        )
        assertEquals(
            DownloadNotification(DownloadStatus.WAITING),
            downloadNotification(mapOf(a to waiting)),
        )
        assertEquals(DownloadNotification(), downloadNotification(emptyMap()))
    }

    @Test
    fun ordinaryJobSchedulesInBackgroundButUserInitiatedJobWaitsForVisibility() {
        watch(userInitiated = false, foreground = false) {
            assertEquals(JobKey(false, false) to 800L, scheduled.single())
            mobile(true)
            assertEquals(JobKey(false, true), pending)
        }
        watch(foreground = false) {
            assertTrue(scheduled.isEmpty())
            visible.value = true
            assertEquals(wifiKey, pending)
            visible.value = false
            assertEquals(0, cancels)
            assertEquals(1, scheduled.size)
        }
    }

    @Test
    fun changingMobileDataReplacesBothWaitingAndRunningJobsEvenBeforeOldStopArrives() = watch {
        states.value = mapOf(a to wifi)
        mobile(true)
        assertEquals(JobKey(true, true), pending)
        start()
        mobile(false)
        assertEquals(wifiKey, pending)
        mobile(true)
        assertEquals(JobKey(true, true), pending)
        assertTrue(planner.stopped(states.value))
        start()
        states.value = mapOf(a to running.copy(bytes = 700))
        assertEquals(4, scheduled.size)
        assertEquals(0, cancels)
        assertEquals(0, finished)
    }

    @Test
    fun changingNetworkWhileHiddenWaitsForTheNextVisibleWindow() = watch {
        start()
        visible.value = false
        mobile(true)
        assertEquals(wifiKey, pending)
        visible.value = true
        assertEquals(JobKey(true, true), pending)
    }

    @Test
    fun stopDetachesOldRunAndLetsAndroidRetryWhenNetworkReturns() = watch {
        start()
        states.value = mapOf(a to waiting)
        assertTrue(planner.stopped(states.value))
        states.value = active
        assertEquals(1, scheduled.size)
        var newRunFinished = false
        planner.started { newRunFinished = true }
        states.value = mapOf(a to done)
        assertTrue(newRunFinished)
        assertEquals(0, finished)
        assertFalse(planner.stopped(states.value))
    }

    @Test
    fun pauseCancelsPendingJobAndStoppedRunNeverFinishesAgain() = watch {
        start()
        assertTrue(planner.stopped(states.value))
        states.value = mapOf(a to paused)
        assertNull(pending)
        assertEquals(1, cancels)
        assertEquals(0, finished)
    }

    @Test
    fun requestDuringJobFinishedReplacesTheStillPendingJob() = watch {
        planner.started {
            finished++
            states.value = mapOf(a to done, b to waiting.copy(totalBytes = 3_000))
        }
        states.value = mapOf(a to done)
        assertEquals(1, finished)
        assertEquals(2, scheduled.size)
        assertEquals(wifiKey to 3_000L, scheduled.last())
        assertEquals(0, cancels)
    }

    @Test
    fun schedulingRefusalOrExceptionDoesNotCrashOrRetryOnProgress() {
        for (error in
            listOf(
                null,
                IllegalArgumentException(),
                IllegalStateException(),
                SecurityException(),
            )) {
            watch(foreground = false) {
                allow = false
                failure = error
                visible.value = true
                states.value = mapOf(a to running.copy(bytes = 500))
                assertEquals(1, scheduled.size)
                assertNull(pending)
                failure = null
                allow = true
                visible.value = false
                visible.value = true
                assertEquals(2, scheduled.size)
                assertEquals(wifiKey, pending)
            }
        }
    }

    @Test
    fun startupDoesNotCancelAPendingJobOrForgetAStopBeforeTheFirstSnapshot() =
        watch(cold = true) {
            pending = wifiKey
            visible.value = false
            start()
            assertTrue(planner.stopped(states.value))
            start()
            storage.value = Storage(freeBytes = 42)
            assertEquals(0, finished)
            states.value = active
            assertEquals(0, cancels)
            assertEquals(0, finished)
            states.value = emptyMap()
            assertEquals(1, finished)
        }

    @Test
    fun emptyGraceCannotExpireBeforeTheFirstStorageMeasurement() = runBlocking {
        val downloads = FakeDownloads()
        val load = launch(Dispatchers.Unconfined) { downloads.awaitSnapshot(emptyGraceMs = 0) }
        assertTrue(load.isActive)
        downloads.storage.value = Storage(freeBytes = 42)
        assertTrue(load.isCompleted)
        val waiting = launch(Dispatchers.Unconfined) { FakeDownloads().awaitSnapshot() }
        waiting.cancelAndJoin()
        assertTrue(waiting.isCancelled)
    }

    @Test
    fun coldPauseWaitsForRowsAndForThePauseToTakeEffect() = runBlocking {
        val downloads = FakeDownloads()
        val pause = launch(Dispatchers.Unconfined) { downloads.pauseActive() }
        assertTrue(pause.isActive)
        downloads.states.value = mapOf(a to running, b to wifi, list.id to done)
        assertEquals(setOf(a, b), downloads.pausedIds)
        assertTrue(pause.isActive)
        downloads.states.value = mapOf(a to paused, b to paused, list.id to done)
        assertTrue(pause.isCompleted)
    }

    @Test
    fun firstDownloadConsumesThePromptEvenIfAlreadyGrantedOrLaterRevoked() {
        for (sdk in listOf(28, 32, 33, 34, 37)) {
            for (granted in listOf(true, false)) {
                var asked = false
                var count = 0
                repeat(2) {
                    firstDownload(sdk, asked, granted && it == 0, { asked = true }, { count++ })
                }
                assertEquals(sdk >= 33, asked)
                assertEquals(if (sdk >= 33 && !granted) 1 else 0, count)
            }
        }
    }

    @Test
    fun permissionGrantedAfterAnIndeterminateDownloadStartedRepostsItsNotification() = runBlocking {
        val granted = MutableStateFlow(false)
        val updates = MutableStateFlow(DownloadNotification(DownloadStatus.RUNNING))
        val shown = mutableListOf<DownloadNotification>()
        val observer =
            launch(Dispatchers.Unconfined) {
                collectNotifications(updates, granted, { 0L }) {
                    if (granted.value) shown += it
                }
            }
        assertTrue(shown.isEmpty())
        granted.value = true
        assertEquals(updates.value, shown.single())
        observer.cancelAndJoin()
    }

    @Test
    fun progressIsCoalescedButPhaseChangesArriveImmediately() = runBlocking {
        var now = 0L
        var wait = 0L
        var gate = CompletableDeferred<Unit>()
        val updates = MutableStateFlow(DownloadNotification())
        val posted = mutableListOf<DownloadNotification>()
        val collector =
            launch(Dispatchers.Unconfined) {
                collectNotifications(
                    updates,
                    MutableStateFlow(false),
                    { now },
                    {
                        wait = it
                        gate = CompletableDeferred()
                        gate.await()
                    },
                ) {
                    posted += it
                }
            }
        now = 100
        updates.value = DownloadNotification(DownloadStatus.RUNNING, 10)
        assertEquals(10, posted.single().progressPercent)
        now = 300
        updates.value = DownloadNotification(DownloadStatus.RUNNING, 25)
        assertEquals(800L, wait)
        now = 600
        updates.value = DownloadNotification(DownloadStatus.RUNNING, 45)
        assertEquals(500L, wait)
        assertEquals(1, posted.size)
        now = 1_100
        gate.complete(Unit)
        assertEquals(45, posted.last().progressPercent)
        now = 1_300
        updates.value = DownloadNotification(DownloadStatus.WAITING_FOR_WIFI, 45)
        assertEquals(3, posted.size)
        assertEquals(DownloadStatus.WAITING_FOR_WIFI, posted.last().phase)
        collector.cancelAndJoin()
    }

    private fun watch(
        userInitiated: Boolean = true,
        foreground: Boolean = true,
        cold: Boolean = false,
        test: Harness.() -> Unit,
    ) = runBlocking {
        val h = Harness(userInitiated, foreground)
        if (!cold) h.states.value = active
        val observer = launch(Dispatchers.Unconfined) { h.planner.watch(h, h.settings, h.visible) }
        try {
            h.test()
        } finally {
            observer.cancelAndJoin()
        }
    }

    private class Harness(userInitiated: Boolean, foreground: Boolean) : FakeDownloads() {
        val settings = MutableStateFlow(Preferences())
        val visible = MutableStateFlow(foreground)
        var pending: JobKey? = null
        var finished = 0
        var cancels = 0
        var allow = true
        var failure: RuntimeException? = null
        val scheduled = mutableListOf<Pair<JobKey, Long?>>()
        val planner =
            DownloadJobPlanner(
                userInitiated,
                { pending },
                { key, bytes ->
                    scheduled += key to bytes
                    failure?.let { throw it }
                    if (allow) pending = key
                    allow
                },
                {
                    cancels++
                    pending = null
                },
            )

        fun mobile(enabled: Boolean) {
            settings.value = Preferences(downloadOnMobileData = enabled)
        }

        fun start() = planner.started { finished++ }
    }

    private open class FakeDownloads : Downloads {
        override val states = MutableStateFlow(emptyMap<ItemId, Download>())
        override val asked = MutableStateFlow(emptyList<Item>())
        override val storage = MutableStateFlow(Storage())
        var pausedIds = emptySet<ItemId>()

        override fun pause(ids: Set<ItemId>) {
            pausedIds = ids
        }

        override fun resume(ids: Set<ItemId>) = error("Unexpected resume")

        override fun start(item: Item) = error("Unexpected start")

        override fun startList(list: ItemId) = error("Unexpected list")

        override suspend fun remove(ids: Set<ItemId>) = error("Unexpected removal")
    }
}
