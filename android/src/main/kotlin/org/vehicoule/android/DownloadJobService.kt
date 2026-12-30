package org.vehicoule.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.vehicoule.api.Download
import org.vehicoule.api.Downloads
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences
import org.vehicoule.api.Settings

/** Connects [DownloadJobService] and [DownloadPauseReceiver] to the application's engine. */
interface DownloadHost {
    val downloads: Downloads
    val settings: Settings
    val downloadJobs: DownloadJobController
}

/**
 * Watches download states, settings, and app visibility to keep one [DownloadJobService] scheduled
 * whenever downloads need background execution. All mutations run on the main thread alongside
 * [JobService] callbacks.
 */
class DownloadJobController(
    private val context: Context,
    private val visible: StateFlow<Boolean>,
    private val scope: CoroutineScope,
) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val planner =
        DownloadJobPlanner(
            sdkInt = Build.VERSION.SDK_INT,
            pendingKey = ::readPendingKey,
            schedule = ::scheduleJob,
            cancel = { scheduler.cancel(DOWNLOAD_JOB_ID) },
        )

    private var statesFlow: StateFlow<Map<ItemId, Download>>? = null
    private var settingsFlow: StateFlow<Preferences>? = null
    private var watchJob: Job? = null

    fun watch(states: StateFlow<Map<ItemId, Download>>, settings: StateFlow<Preferences>) {
        if (watchJob != null) return
        statesFlow = states
        settingsFlow = settings
        watchJob =
            scope.launch(Dispatchers.Main.immediate) {
                combine(
                        states.map(::hasActiveDownloads).distinctUntilChanged(),
                        settings.map { it.downloadOnMobileData }.distinctUntilChanged(),
                        visible,
                    ) { _, _, _ ->
                    }
                    .collect { reconcileNow() }
            }
    }

    internal fun onJobStarted(key: JobKey) {
        planner.onJobStarted(key)
    }

    internal fun onJobStopped(rescheduled: Boolean) {
        planner.onJobStopped(rescheduled)
        reconcileNow()
    }

    internal fun onJobFinished() {
        planner.onJobFinished()
        reconcileNow()
    }

    private fun reconcileNow() {
        val states = statesFlow?.value ?: return
        val preferences = settingsFlow?.value ?: return
        planner.reconcile(states, preferences, visible.value)
    }

    private fun readPendingKey(): JobKey? {
        val pending = scheduler.getPendingJob(DOWNLOAD_JOB_ID) ?: return null
        val userInitiated =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && pending.isUserInitiated
        val network =
            if (pending.extras.getBoolean(EXTRA_MOBILE_DATA, false)) JobNetwork.ANY
            else JobNetwork.UNMETERED
        return JobKey(userInitiated = userInitiated, network = network)
    }

    private fun scheduleJob(spec: DownloadJobSpec): Boolean {
        val networkRequest =
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .apply {
                    if (spec.key.network == JobNetwork.UNMETERED) {
                        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    }
                }
                .build()

        val extras =
            PersistableBundle().apply {
                putBoolean(EXTRA_MOBILE_DATA, spec.key.network == JobNetwork.ANY)
            }

        val builder =
            JobInfo.Builder(DOWNLOAD_JOB_ID, ComponentName(context, DownloadJobService::class.java))
                .setRequiredNetwork(networkRequest)
                .setExtras(extras)
        spec.estimatedBytes?.let { builder.setEstimatedNetworkBytes(it, 0L) }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && spec.key.userInitiated
        ) {
            builder.setUserInitiated(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            builder.setTraceTag(DOWNLOAD_TRACE_TAG)
        }

        return try {
            scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }
}

/**
 * Keeps the process alive while the engine downloads. Uses a user-initiated data transfer job on
 * Android 14+ and an ordinary job before 14.
 */
class DownloadJobService : JobService() {

    private class RunningJob(
        // Hold JobParameters strongly until finish/stop so Android 16 never flags an abandoned job.
        val params: JobParameters,
        val scope: CoroutineScope,
    )

    private var running: RunningJob? = null
    private var lastReportedEstimateBytes: Long? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val host = application as? DownloadHost ?: return false
        running?.scope?.cancel()

        val key = jobKeyOf(params)
        // Mark the job running before accessing host.downloads so the lazy engine start won't race.
        host.downloadJobs.onJobStarted(key)

        val states = host.downloads.states
        val initial = initialNotification(states.value)
        lastReportedEstimateBytes = estimatedRemainingBytes(states.value)
        ensureNotificationChannel()
        val startedAtMs = SystemClock.elapsedRealtime()
        // UIDT jobs on Android 14+ require setNotification promptly in onStartJob to avoid ANR.
        showNotification(params, initial)

        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        running = RunningJob(params, jobScope)

        jobScope.launch {
            collectThrottledNotifications(
                states = states,
                initial = initial,
                initialPostedAtMs = startedAtMs,
                nowMs = SystemClock::elapsedRealtime,
            ) { next ->
                if (running?.params !== params) return@collectThrottledNotifications
                showNotification(params, next)
                updateEstimateIfNeeded(params, states.value)
            }
        }

        jobScope.launch {
            awaitDownloadsFinished(states)
            if (running?.params !== params) return@launch
            finishRun(params, host)
        }

        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val host = application as? DownloadHost
        if (running?.params === params) {
            running?.scope?.cancel()
            running = null
        }
        lastReportedEstimateBytes = null
        cancelLegacyNotification()
        val reschedule = shouldRescheduleOnStop(host?.downloads?.states?.value.orEmpty())
        host?.downloadJobs?.onJobStopped(rescheduled = reschedule)
        return reschedule
    }

    override fun onDestroy() {
        val active = running
        running = null
        lastReportedEstimateBytes = null
        active?.scope?.cancel()
        cancelLegacyNotification()
        if (active != null) {
            (application as? DownloadHost)?.downloadJobs?.onJobStopped(rescheduled = false)
        }
        super.onDestroy()
    }

    private fun finishRun(params: JobParameters, host: DownloadHost) {
        val active = running ?: return
        if (active.params !== params) return
        running = null
        lastReportedEstimateBytes = null
        active.scope.cancel()
        cancelLegacyNotification()
        jobFinished(params, false)
        host.downloadJobs.onJobFinished()
    }

    private fun jobKeyOf(params: JobParameters): JobKey {
        val userInitiated =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                params.isUserInitiatedJob
        val network =
            if (params.extras.getBoolean(EXTRA_MOBILE_DATA, false)) JobNetwork.ANY
            else JobNetwork.UNMETERED
        return JobKey(userInitiated = userInitiated, network = network)
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel =
            NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
        manager.createNotificationChannel(channel)
    }

    private fun showNotification(params: JobParameters, state: DownloadNotification) {
        val notification = buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Always attach on Android 14+, even if POST_NOTIFICATIONS was denied, to satisfy UIDT.
            setNotification(
                params,
                DOWNLOAD_NOTIFICATION_ID,
                notification,
                JOB_END_NOTIFICATION_POLICY_REMOVE,
            )
        } else {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.areNotificationsEnabled()) {
                manager.notify(DOWNLOAD_NOTIFICATION_ID, notification)
            }
        }
    }

    private fun cancelLegacyNotification() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            getSystemService(NotificationManager::class.java).cancel(DOWNLOAD_NOTIFICATION_ID)
        }
    }

    private fun updateEstimateIfNeeded(params: JobParameters, states: Map<ItemId, Download>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val remaining = estimatedRemainingBytes(states) ?: return
        val previous = lastReportedEstimateBytes
        if (previous == null || remaining > previous) {
            lastReportedEstimateBytes = remaining
            updateEstimatedNetworkBytes(params, remaining, 0L)
        }
    }

    private fun buildNotification(state: DownloadNotification): Notification {
        val title =
            when (state.phase) {
                NotificationPhase.STARTING ->
                    getString(R.string.download_notification_starting_title)
                NotificationPhase.RUNNING -> getString(R.string.download_notification_running_title)
                NotificationPhase.WAITING_FOR_WIFI,
                NotificationPhase.WAITING -> getString(R.string.download_notification_waiting_title)
            }
        val text =
            when (state.phase) {
                NotificationPhase.STARTING ->
                    getString(R.string.download_notification_starting_text)
                NotificationPhase.RUNNING ->
                    state.progressPercent?.let {
                        getString(R.string.download_notification_progress_percent, it)
                    } ?: getString(R.string.download_notification_running_indeterminate)
                NotificationPhase.WAITING_FOR_WIFI ->
                    getString(R.string.download_notification_waiting_wifi)
                NotificationPhase.WAITING ->
                    getString(R.string.download_notification_waiting_network)
            }

        val openApp =
            PendingIntent.getActivity(
                this,
                DOWNLOAD_NOTIFICATION_ID,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            Notification.Builder(this, DOWNLOAD_CHANNEL_ID)
                .setSmallIcon(R.drawable.icon)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(openApp)

        when {
            state.phase == NotificationPhase.STARTING -> builder.setProgress(0, 0, true)
            state.progressPercent != null -> builder.setProgress(100, state.progressPercent, false)
            state.phase == NotificationPhase.RUNNING -> builder.setProgress(0, 0, true)
            else -> builder.setProgress(0, 0, false)
        }

        if (state.showPauseAction) {
            val pauseIntent =
                PendingIntent.getBroadcast(
                    this,
                    DOWNLOAD_NOTIFICATION_ID,
                    Intent(this, DownloadPauseReceiver::class.java)
                        .setAction(ACTION_PAUSE_DOWNLOADS),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val action =
                Notification.Action.Builder(
                        null as Icon?,
                        getString(R.string.download_action_pause),
                        pauseIntent,
                    )
                    .build()
            builder.addAction(action)
        }

        return builder.build()
    }
}

/** Handles the download notification's Pause button without forcing a Task Manager kill. */
class DownloadPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_PAUSE_DOWNLOADS) return
        val downloads = (context.applicationContext as? DownloadHost)?.downloads ?: return
        val activeIds = activeDownloadIds(downloads.states.value)
        if (activeIds.isNotEmpty()) downloads.pause(activeIds)
    }
}
