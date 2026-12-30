package org.vehicoule.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences

internal const val DOWNLOAD_JOB_ID = 4_100
internal const val DOWNLOAD_NOTIFICATION_ID = 4_100
internal const val DOWNLOAD_CHANNEL_ID = "vehicoule.downloads"
internal const val ACTION_PAUSE_DOWNLOADS = "org.vehicoule.PAUSE_DOWNLOADS"
internal const val EXTRA_MOBILE_DATA = "mobile_data"
internal const val DOWNLOAD_TRACE_TAG = "vehicoule.downloads"

internal const val UIDT_MIN_API = 34
internal const val NOTIFICATION_PERMISSION_MIN_API = 33
internal const val PROGRESS_INTERVAL_MS = 1_000L
internal const val STARTUP_GRACE_MS = 2_000L

internal enum class JobNetwork {
    ANY,
    UNMETERED,
}

/** Identity of a scheduled or running job; changing this replaces the job. */
internal data class JobKey(val userInitiated: Boolean, val network: JobNetwork)

internal data class DownloadJobSpec(
    val key: JobKey,
    /** Remaining bytes when known; null when no active download announces a positive remainder. */
    val estimatedBytes: Long?,
)

internal sealed interface JobAction {
    data class Schedule(val spec: DownloadJobSpec) : JobAction

    data object Cancel : JobAction

    data object Defer : JobAction

    data object Keep : JobAction
}

internal enum class NotificationPhase {
    STARTING,
    RUNNING,
    WAITING_FOR_WIFI,
    WAITING,
}

internal data class DownloadNotification(
    val phase: NotificationPhase,
    /** 0..100 when determinate, null when indeterminate or not applicable. */
    val progressPercent: Int?,
    val showPauseAction: Boolean,
)

internal fun DownloadStatus.keepsJobAlive(): Boolean =
    this == DownloadStatus.WAITING ||
        this == DownloadStatus.WAITING_FOR_WIFI ||
        this == DownloadStatus.RUNNING

internal fun hasActiveDownloads(states: Map<ItemId, Download>): Boolean =
    states.values.any { it.status.keepsJobAlive() }

internal fun activeDownloadIds(states: Map<ItemId, Download>): Set<ItemId> =
    states.filterValues { it.status.keepsJobAlive() }.keys

internal fun estimatedRemainingBytes(states: Map<ItemId, Download>): Long? {
    var total = 0L
    var known = false
    for (download in states.values) {
        if (!download.status.keepsJobAlive()) continue
        val expected = download.totalBytes ?: continue
        if (expected <= 0L) continue
        known = true
        val remaining = (expected - download.bytes).coerceAtLeast(0L)
        total = if (Long.MAX_VALUE - total < remaining) Long.MAX_VALUE else total + remaining
    }
    return if (known && total > 0L) total else null
}

internal fun desiredDownloadJob(
    states: Map<ItemId, Download>,
    preferences: Preferences,
    sdkInt: Int,
): DownloadJobSpec? {
    if (!hasActiveDownloads(states)) return null
    val network = if (preferences.downloadOnMobileData) JobNetwork.ANY else JobNetwork.UNMETERED
    return DownloadJobSpec(
        key = JobKey(userInitiated = sdkInt >= UIDT_MIN_API, network = network),
        estimatedBytes = estimatedRemainingBytes(states),
    )
}

internal fun decideJobAction(
    desired: DownloadJobSpec?,
    runningKey: JobKey?,
    pendingKey: JobKey?,
    appVisible: Boolean,
    skipRetryForKey: JobKey? = null,
): JobAction {
    if (desired == null) {
        // A running job finishes itself after its startup grace so we never cancel a cold start.
        return if (runningKey == null && pendingKey != null) JobAction.Cancel else JobAction.Keep
    }
    val currentKey = runningKey ?: pendingKey
    if (currentKey == desired.key) return JobAction.Keep
    if (desired.key.userInitiated && !appVisible) return JobAction.Defer
    if (skipRetryForKey == desired.key) return JobAction.Keep
    return JobAction.Schedule(desired)
}

internal fun shouldRescheduleOnStop(states: Map<ItemId, Download>): Boolean =
    hasActiveDownloads(states)

internal fun downloadNotification(states: Map<ItemId, Download>): DownloadNotification? {
    val active = states.values.filter { it.status.keepsJobAlive() }
    if (active.isEmpty()) return null

    val phase =
        when {
            active.any { it.status == DownloadStatus.RUNNING } -> NotificationPhase.RUNNING
            active.any { it.status == DownloadStatus.WAITING_FOR_WIFI } ->
                NotificationPhase.WAITING_FOR_WIFI
            else -> NotificationPhase.WAITING
        }

    var downloaded = 0.0
    var total = 0.0
    for (download in active) {
        val expected = download.totalBytes ?: continue
        if (expected <= 0L) continue
        downloaded += download.bytes.coerceIn(0L, expected).toDouble()
        total += expected.toDouble()
    }
    val percent = if (total > 0.0) ((downloaded / total) * 100.0).toInt().coerceIn(0, 100) else null
    return DownloadNotification(phase = phase, progressPercent = percent, showPauseAction = true)
}

internal fun initialNotification(states: Map<ItemId, Download>): DownloadNotification =
    downloadNotification(states)
        ?: DownloadNotification(
            phase = NotificationPhase.STARTING,
            progressPercent = null,
            showPauseAction = false,
        )

internal fun shouldAskNotificationPermission(
    sdkInt: Int,
    hasActiveDownloads: Boolean,
    alreadyGranted: Boolean,
    alreadyAsked: Boolean,
): Boolean =
    sdkInt >= NOTIFICATION_PERMISSION_MIN_API &&
        hasActiveDownloads &&
        !alreadyGranted &&
        !alreadyAsked

/**
 * Pure coordinator keeping Android's single download job aligned with [Download] states,
 * [Preferences], and foreground visibility.
 */
internal class DownloadJobPlanner(
    private val sdkInt: Int,
    private val pendingKey: () -> JobKey?,
    private val schedule: (DownloadJobSpec) -> Boolean,
    private val cancel: () -> Unit,
) {
    private var runningKey: JobKey? = null
    private var awaitingTeardown = false
    private var failedKey: JobKey? = null
    private var wasVisible = false
    private var hadDesired = false

    fun onJobStarted(key: JobKey) {
        runningKey = key
        awaitingTeardown = false
        failedKey = null
    }

    fun onJobStopped(rescheduled: Boolean) {
        runningKey = null
        if (!rescheduled) awaitingTeardown = true
    }

    fun onJobFinished() {
        runningKey = null
        // jobFinished IPC is async: do not mistake the dying job for a pending one if new work
        // arrives.
        awaitingTeardown = true
    }

    fun reconcile(
        states: Map<ItemId, Download>,
        preferences: Preferences,
        appVisible: Boolean,
    ): JobAction {
        val desired = desiredDownloadJob(states, preferences, sdkInt)
        val hasDesired = desired != null
        if ((appVisible && !wasVisible) || (hasDesired && !hadDesired)) {
            failedKey = null
        }
        if (desired != null && failedKey != null && failedKey != desired.key) {
            failedKey = null
        }
        wasVisible = appVisible
        hadDesired = hasDesired

        val rawPending = pendingKey()
        if (rawPending == null) awaitingTeardown = false
        val effectivePending = if (awaitingTeardown) null else rawPending

        val action =
            decideJobAction(
                desired = desired,
                runningKey = runningKey,
                pendingKey = effectivePending,
                appVisible = appVisible,
                skipRetryForKey = failedKey,
            )
        when (action) {
            is JobAction.Schedule -> {
                if (schedule(action.spec)) {
                    awaitingTeardown = false
                    failedKey = null
                } else {
                    failedKey = action.spec.key
                }
            }
            JobAction.Cancel -> {
                cancel()
                failedKey = null
            }
            JobAction.Defer,
            JobAction.Keep -> Unit
        }
        return action
    }
}

/**
 * Waits until no active download remains. In a fresh process the database may still be loading, so
 * an initially idle state is given a short grace window before concluding there is nothing to do.
 */
internal suspend fun awaitDownloadsFinished(
    states: StateFlow<Map<ItemId, Download>>,
    waitGrace: suspend () -> Unit = { delay(STARTUP_GRACE_MS) },
) {
    if (!hasActiveDownloads(states.value)) {
        val appeared = awaitActiveWithinGrace(states, waitGrace)
        if (!appeared) return
    }
    states.first { !hasActiveDownloads(it) }
}

private suspend fun awaitActiveWithinGrace(
    states: StateFlow<Map<ItemId, Download>>,
    waitGrace: suspend () -> Unit,
): Boolean = coroutineScope {
    val outcome = CompletableDeferred<Boolean>()
    val activeJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
            states.first { hasActiveDownloads(it) }
            outcome.complete(true)
        }
    val graceJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
            waitGrace()
            outcome.complete(false)
        }
    try {
        outcome.await()
    } finally {
        activeJob.cancel()
        graceJob.cancel()
    }
}

/**
 * Emits notification updates at most once per [minIntervalMs] for progress changes while applying
 * phase transitions immediately and delivering the latest trailing progress value.
 */
internal suspend fun collectThrottledNotifications(
    states: Flow<Map<ItemId, Download>>,
    initial: DownloadNotification,
    initialPostedAtMs: Long,
    nowMs: () -> Long,
    minIntervalMs: Long = PROGRESS_INTERVAL_MS,
    waitMs: suspend (Long) -> Unit = ::delay,
    onNotification: suspend (DownloadNotification) -> Unit,
) {
    var lastPosted = initial
    var lastPostedAtMs = initialPostedAtMs
    states.map(::downloadNotification).distinctUntilChanged().collectLatest { next ->
        if (next == null || next == lastPosted) return@collectLatest
        if (next.phase == lastPosted.phase && next.showPauseAction == lastPosted.showPauseAction) {
            val remaining = (lastPostedAtMs + minIntervalMs) - nowMs()
            if (remaining > 0L) waitMs(remaining)
        }
        onNotification(next)
        lastPosted = next
        lastPostedAtMs = nowMs()
    }
}
