package org.vehicoule.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences

class DownloadJobTest {

    private val trackA = ItemId("track-a")
    private val trackB = ItemId("track-b")
    private val listA = ItemId("list-a")

    private fun dl(status: DownloadStatus, bytes: Long = 0, total: Long? = null) =
        Download(status = status, bytes = bytes, totalBytes = total)

    private suspend fun drain() = repeat(6) { yield() }

    @Test
    fun desiredJobUsesUidtFromApi34AndOrdinaryBefore() {
        val states = mapOf(trackA to dl(DownloadStatus.RUNNING, 200, 1_000))
        val wifiOnly = Preferences(downloadOnMobileData = false)
        val anyNet = Preferences(downloadOnMobileData = true)

        assertEquals(
            DownloadJobSpec(JobKey(false, JobNetwork.UNMETERED), 800L),
            desiredDownloadJob(states, wifiOnly, sdkInt = 28),
        )
        assertEquals(
            DownloadJobSpec(JobKey(false, JobNetwork.ANY), 800L),
            desiredDownloadJob(states, anyNet, sdkInt = 33),
        )
        assertEquals(
            DownloadJobSpec(JobKey(true, JobNetwork.UNMETERED), 800L),
            desiredDownloadJob(states, wifiOnly, sdkInt = 34),
        )
        assertEquals(
            DownloadJobSpec(JobKey(true, JobNetwork.ANY), 800L),
            desiredDownloadJob(states, anyNet, sdkInt = 37),
        )
    }

    @Test
    fun desiredJobIsNullWhenOnlyInactiveStatusesExist() {
        val inactive =
            mapOf(
                trackA to dl(DownloadStatus.PAUSED, 100, 1_000),
                trackB to dl(DownloadStatus.DONE, 1_000, 1_000),
                listA to dl(DownloadStatus.FAILED, 0, 500),
            )
        assertNull(desiredDownloadJob(inactive, Preferences(), sdkInt = 34))
        assertFalse(shouldRescheduleOnStop(inactive))
        assertEquals(emptySet(), activeDownloadIds(inactive))
    }

    @Test
    fun activeStatusesKeepJobAliveAndEstimateRemainingBytes() {
        val states =
            mapOf(
                trackA to dl(DownloadStatus.WAITING),
                trackB to dl(DownloadStatus.WAITING_FOR_WIFI, 400, 1_000),
                listA to dl(DownloadStatus.PAUSED, 100, 5_000),
            )
        assertTrue(hasActiveDownloads(states))
        assertTrue(shouldRescheduleOnStop(states))
        assertEquals(setOf(trackA, trackB), activeDownloadIds(states))
        assertEquals(600L, estimatedRemainingBytes(states))

        assertNull(estimatedRemainingBytes(mapOf(trackA to dl(DownloadStatus.RUNNING, 500, null))))
        assertNull(
            estimatedRemainingBytes(mapOf(trackA to dl(DownloadStatus.RUNNING, 1_000, 1_000))),
        )
    }

    @Test
    fun uidtWantedWhileInvisibleDefersUntilAppBecomesVisible() {
        val harness = PlannerHarness(sdkInt = 34)
        val states = mapOf(trackA to dl(DownloadStatus.WAITING, 0, 2_000))

        assertEquals(JobAction.Defer, harness.planner.reconcile(states, Preferences(), false))
        assertTrue(harness.scheduled.isEmpty())

        assertIs<JobAction.Schedule>(harness.planner.reconcile(states, Preferences(), true))
        assertEquals(1, harness.scheduled.size)
        assertEquals(JobKey(true, JobNetwork.UNMETERED), harness.pendingKey)
    }

    @Test
    fun ordinaryJobSchedulesEvenWhenAppIsNotVisible() {
        val harness = PlannerHarness(sdkInt = 33)
        val states = mapOf(trackA to dl(DownloadStatus.WAITING))

        assertIs<JobAction.Schedule>(harness.planner.reconcile(states, Preferences(), false))
        assertEquals(JobKey(false, JobNetwork.UNMETERED), harness.pendingKey)
    }

    @Test
    fun switchingWifiToAnyNetworkReplacesWaitingJob() {
        val harness = PlannerHarness(sdkInt = 34)
        val waiting = mapOf(trackA to dl(DownloadStatus.WAITING_FOR_WIFI, 0, 5_000))

        assertIs<JobAction.Schedule>(
            harness.planner.reconcile(waiting, Preferences(downloadOnMobileData = false), true),
        )
        assertEquals(JobNetwork.UNMETERED, harness.pendingKey?.network)

        val replaced =
            harness.planner.reconcile(waiting, Preferences(downloadOnMobileData = true), true)
        assertIs<JobAction.Schedule>(replaced)
        assertEquals(JobNetwork.ANY, replaced.spec.key.network)
        assertEquals(2, harness.scheduled.size)
    }

    @Test
    fun progressTicksDoNotRescheduleRunningOrPendingJob() {
        val harness = PlannerHarness(sdkInt = 35)
        val prefs = Preferences(downloadOnMobileData = false)
        val start = mapOf(trackA to dl(DownloadStatus.RUNNING, 0, 10_000))

        assertIs<JobAction.Schedule>(harness.planner.reconcile(start, prefs, true))
        harness.planner.onJobStarted(JobKey(true, JobNetwork.UNMETERED))

        val mid = mapOf(trackA to dl(DownloadStatus.RUNNING, 4_000, 10_000))
        assertEquals(JobAction.Keep, harness.planner.reconcile(mid, prefs, true))
        assertEquals(1, harness.scheduled.size)
        assertEquals(0, harness.cancels)
    }

    @Test
    fun freshProcessStartDoesNotCancelRunningJobBeforeDatabaseLoads() {
        val harness = PlannerHarness(sdkInt = 36)
        val key = JobKey(true, JobNetwork.UNMETERED)
        harness.pendingKey = key
        harness.planner.onJobStarted(key)

        assertEquals(JobAction.Keep, harness.planner.reconcile(emptyMap(), Preferences(), false))
        assertEquals(0, harness.cancels)
        assertTrue(harness.scheduled.isEmpty())
    }

    @Test
    fun pausingAllDownloadsCancelsPendingJob() {
        val harness = PlannerHarness(sdkInt = 34)
        val waiting = mapOf(trackA to dl(DownloadStatus.WAITING_FOR_WIFI))
        assertIs<JobAction.Schedule>(harness.planner.reconcile(waiting, Preferences(), true))

        val paused = mapOf(trackA to dl(DownloadStatus.PAUSED))
        assertEquals(JobAction.Cancel, harness.planner.reconcile(paused, Preferences(), true))
        assertEquals(1, harness.cancels)
        assertNull(harness.pendingKey)
    }

    @Test
    fun newDownloadAskedAsJobFinishesSchedulesImmediatelyEvenBeforeSystemClearsPending() {
        val harness = PlannerHarness(sdkInt = 34)
        val key = JobKey(true, JobNetwork.UNMETERED)
        val statesA = mapOf(trackA to dl(DownloadStatus.RUNNING, 900, 1_000))

        assertIs<JobAction.Schedule>(harness.planner.reconcile(statesA, Preferences(), true))
        harness.planner.onJobStarted(key)

        // Job A finishes, but system_server hasn't cleared getPendingJob yet while Track B arrives.
        harness.planner.onJobFinished()
        val statesB =
            mapOf(
                trackA to dl(DownloadStatus.DONE, 1_000, 1_000),
                trackB to dl(DownloadStatus.WAITING, 0, 3_000),
            )
        val action = harness.planner.reconcile(statesB, Preferences(), true)
        assertIs<JobAction.Schedule>(action)
        assertEquals(2, harness.scheduled.size)
        assertEquals(3_000L, action.spec.estimatedBytes)
    }

    @Test
    fun taskManagerKillAllowsReschedulingWhenUserReopensApp() {
        val harness = PlannerHarness(sdkInt = 34)
        val running = mapOf(trackA to dl(DownloadStatus.RUNNING, 250, 1_000))

        assertEquals(JobAction.Defer, harness.planner.reconcile(running, Preferences(), false))
        assertIs<JobAction.Schedule>(harness.planner.reconcile(running, Preferences(), true))
        assertEquals(1, harness.scheduled.size)
    }

    @Test
    fun refusedScheduleDoesNotSpamRetriesUntilVisibilityOrConfigChanges() {
        val harness = PlannerHarness(sdkInt = 34, allowSchedule = false)
        val s1 = mapOf(trackA to dl(DownloadStatus.RUNNING, 100, 1_000))
        val s2 = mapOf(trackA to dl(DownloadStatus.RUNNING, 200, 1_000))

        assertIs<JobAction.Schedule>(harness.planner.reconcile(s1, Preferences(), true))
        assertEquals(JobAction.Keep, harness.planner.reconcile(s2, Preferences(), true))
        assertEquals(1, harness.scheduled.size)

        harness.allowSchedule = true
        assertEquals(JobAction.Defer, harness.planner.reconcile(s2, Preferences(), false))
        assertIs<JobAction.Schedule>(harness.planner.reconcile(s2, Preferences(), true))
        assertEquals(2, harness.scheduled.size)
    }

    @Test
    fun onStopJobWithRescheduleKeepsWaitingJobWithoutImmediateReschedule() {
        val harness = PlannerHarness(sdkInt = 34)
        val key = JobKey(true, JobNetwork.UNMETERED)
        val active = mapOf(trackA to dl(DownloadStatus.WAITING))

        assertIs<JobAction.Schedule>(harness.planner.reconcile(active, Preferences(), true))
        harness.planner.onJobStarted(key)
        harness.planner.onJobStopped(rescheduled = true)

        assertEquals(JobAction.Keep, harness.planner.reconcile(active, Preferences(), true))
        assertEquals(1, harness.scheduled.size)
    }

    @Test
    fun notificationDescribesPhaseProgressAndPauseAction() {
        assertEquals(
            DownloadNotification(NotificationPhase.STARTING, null, false),
            initialNotification(emptyMap()),
        )
        assertNull(downloadNotification(emptyMap()))

        val running =
            mapOf(
                trackA to dl(DownloadStatus.RUNNING, 500, 1_000),
                trackB to dl(DownloadStatus.WAITING, 0, 1_000),
                listA to dl(DownloadStatus.RUNNING, 500, 2_000),
            )
        assertEquals(
            DownloadNotification(NotificationPhase.RUNNING, 25, true),
            downloadNotification(running),
        )
        assertEquals(
            DownloadNotification(NotificationPhase.WAITING_FOR_WIFI, null, true),
            downloadNotification(mapOf(trackA to dl(DownloadStatus.WAITING_FOR_WIFI))),
        )
        assertEquals(
            DownloadNotification(NotificationPhase.WAITING, 30, true),
            downloadNotification(mapOf(trackA to dl(DownloadStatus.WAITING, 300, 1_000))),
        )
    }

    @Test
    fun notificationPermissionAskedOnceFromApi33OnFirstActiveDownload() {
        assertFalse(shouldAskNotificationPermission(32, true, false, false))
        assertFalse(shouldAskNotificationPermission(33, false, false, false))
        assertFalse(shouldAskNotificationPermission(33, true, true, false))
        assertFalse(shouldAskNotificationPermission(33, true, false, true))
        assertTrue(shouldAskNotificationPermission(33, true, false, false))
        assertTrue(shouldAskNotificationPermission(37, true, false, false))
    }

    @Test
    fun progressNotificationsUpdateAtMostOncePerSecondWithTrailingDelivery() = runBlocking {
        var now = 0L
        var pendingWait: CompletableDeferred<Unit>? = null
        val waits = mutableListOf<Long>()
        val posted = mutableListOf<Pair<Long, DownloadNotification>>()

        val states = MutableStateFlow<Map<ItemId, Download>>(emptyMap())
        val initial = initialNotification(emptyMap())
        val collector =
            launch(start = CoroutineStart.UNDISPATCHED) {
                collectThrottledNotifications(
                    states = states,
                    initial = initial,
                    initialPostedAtMs = now,
                    nowMs = { now },
                    minIntervalMs = 1_000L,
                    waitMs = { ms ->
                        waits += ms
                        val gate = CompletableDeferred<Unit>()
                        pendingWait = gate
                        gate.await()
                    },
                    onNotification = { posted += now to it },
                )
            }
        drain()

        // Phase change STARTING -> RUNNING posts immediately.
        now = 100L
        states.value = mapOf(trackA to dl(DownloadStatus.RUNNING, 100, 1_000))
        drain()
        assertEquals(1, posted.size)
        assertEquals(100L to 10, posted[0].first to posted[0].second.progressPercent)

        // Rapid progress updates within 1 s coalesce without posting early.
        now = 300L
        states.value = mapOf(trackA to dl(DownloadStatus.RUNNING, 250, 1_000))
        drain()
        assertEquals(1, posted.size)
        assertEquals(800L, waits.last())

        now = 600L
        states.value = mapOf(trackA to dl(DownloadStatus.RUNNING, 450, 1_000))
        drain()
        assertEquals(1, posted.size)
        assertEquals(500L, waits.last())

        // At the 1-second boundary, only the latest trailing value (45%) is posted.
        now = 1_100L
        pendingWait!!.complete(Unit)
        drain()
        assertEquals(2, posted.size)
        assertEquals(1_100L to 45, posted[1].first to posted[1].second.progressPercent)

        // Phase transition RUNNING -> WAITING_FOR_WIFI posts immediately.
        now = 1_300L
        states.value = mapOf(trackA to dl(DownloadStatus.WAITING_FOR_WIFI, 450, 1_000))
        drain()
        assertEquals(3, posted.size)
        assertEquals(NotificationPhase.WAITING_FOR_WIFI, posted[2].second.phase)

        collector.cancel()
        collector.join()
        assertTrue(collector.isCancelled)
    }

    @Test
    fun awaitDownloadsFinishedWaitsForStartupGraceAndCancelsCleanly() = runBlocking {
        // Case 1: Fresh process where DB loads active download before grace expires.
        val states = MutableStateFlow<Map<ItemId, Download>>(emptyMap())
        val grace = CompletableDeferred<Unit>()
        var done = false
        val job1 =
            launch(start = CoroutineStart.UNDISPATCHED) {
                awaitDownloadsFinished(states) { grace.await() }
                done = true
            }
        drain()
        assertFalse(done)
        states.value = mapOf(trackA to dl(DownloadStatus.RUNNING, 10, 100))
        drain()
        assertFalse(done)
        states.value = mapOf(trackA to dl(DownloadStatus.DONE, 100, 100))
        job1.join()
        assertTrue(done)

        // Case 2: Stale job wakes up when DB has no active downloads -> finishes on grace expiry.
        val emptyStates = MutableStateFlow<Map<ItemId, Download>>(emptyMap())
        val grace2 = CompletableDeferred<Unit>()
        var done2 = false
        val job2 =
            launch(start = CoroutineStart.UNDISPATCHED) {
                awaitDownloadsFinished(emptyStates) { grace2.await() }
                done2 = true
            }
        drain()
        assertFalse(done2)
        grace2.complete(Unit)
        job2.join()
        assertTrue(done2)

        // Case 3: Cancellation (simulating onStopJob) ends promptly without leaking coroutines.
        val stuck = MutableStateFlow(mapOf(trackA to dl(DownloadStatus.RUNNING, 0, 100)))
        val job3 =
            launch(start = CoroutineStart.UNDISPATCHED) {
                awaitDownloadsFinished(stuck) { CompletableDeferred<Unit>().await() }
            }
        drain()
        job3.cancel()
        job3.join()
        assertTrue(job3.isCancelled)
    }

    private class PlannerHarness(sdkInt: Int, var allowSchedule: Boolean = true) {
        var pendingKey: JobKey? = null
        val scheduled = mutableListOf<DownloadJobSpec>()
        var cancels = 0

        val planner =
            DownloadJobPlanner(
                sdkInt = sdkInt,
                pendingKey = { pendingKey },
                schedule = { spec ->
                    scheduled += spec
                    if (allowSchedule) {
                        pendingKey = spec.key
                        true
                    } else {
                        false
                    }
                },
                cancel = {
                    cancels++
                    pendingKey = null
                },
            )
    }
}
