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
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Universe

private const val ID = 4_100
private const val CHANNEL = "vehicoule.downloads"
private const val PAUSE = "org.vehicoule.PAUSE_DOWNLOADS"

internal fun Context.downloadJobPlanner(): DownloadJobPlanner {
    val scheduler = getSystemService(JobScheduler::class.java)
    return DownloadJobPlanner(
        userInitiated = Build.VERSION.SDK_INT >= 34,
        pending = {
            scheduler.getPendingJob(ID)?.let {
                JobKey(
                    Build.VERSION.SDK_INT >= 34 && it.isUserInitiated,
                    it.requiredNetwork?.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                    ) == false,
                )
            }
        },
        schedule = { key, bytes ->
            val builder =
                JobInfo.Builder(ID, ComponentName(this, DownloadJobService::class.java))
                    .setRequiredNetworkType(
                        if (key.mobileData) JobInfo.NETWORK_TYPE_ANY
                        else JobInfo.NETWORK_TYPE_UNMETERED,
                    )
            if (Build.VERSION.SDK_INT >= 34) builder.setUserInitiated(true)
            if (bytes != null) builder.setEstimatedNetworkBytes(bytes, 0)
            scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
        },
        cancel = { scheduler.cancel(ID) },
    )
}

/**
 * The engine owns the transfers. This service owns only their notification and process lifetime.
 */
class DownloadJobService : JobService() {
    private val app
        get() = application as App

    private val manager
        get() = getSystemService(NotificationManager::class.java)

    private var observer: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        // Even with notifications disabled, attach one before starting the engine on a cold launch.
        show(params, DownloadNotification())
        val engine = app.engine
        observer?.cancel()
        observer =
            CoroutineScope(Dispatchers.Main).launch {
                val lists =
                    combine(Universe.entries.map { engine.library.lists(it) }) {
                            it.flatMap { rows -> rows }
                        }
                        .onStart { emit(emptyList()) }
                var estimate = 0L
                val updates =
                    combine(engine.downloads.states, lists) { rows, names ->
                        if (Build.VERSION.SDK_INT >= 34) {
                            val bytes = estimatedRemainingBytes(rows) ?: 0L
                            if (bytes > estimate) {
                                updateEstimatedNetworkBytes(params, bytes, 0)
                                estimate = bytes
                            }
                        }
                        downloadNotification(rows, names)
                    }
                collectNotifications(
                    updates,
                    app.notificationsGranted,
                    SystemClock::elapsedRealtime,
                ) {
                    show(params, it)
                }
            }
        app.downloadJobs.started {
            stopObserving()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // One job ID. Android parcels the stop parameters separately from the start parameters.
        stopObserving()
        return app.downloadJobs.stopped(app.engine.downloads.states.value)
    }

    override fun onDestroy() {
        if (observer != null) {
            stopObserving()
            app.downloadJobs.stopped(app.engine.downloads.states.value)
        }
        super.onDestroy()
    }

    private fun stopObserving() {
        observer?.cancel()
        observer = null
        if (Build.VERSION.SDK_INT < 34) manager.cancel(ID)
    }

    private fun show(params: JobParameters, state: DownloadNotification) {
        if (Build.VERSION.SDK_INT < 34 && !manager.areNotificationsEnabled()) return
        val text =
            when (state.phase) {
                null -> R.string.download_notification_starting_text
                DownloadStatus.RUNNING -> R.string.download_notification_running_title
                DownloadStatus.WAITING_FOR_WIFI -> R.string.download_notification_waiting_wifi
                else -> R.string.download_notification_waiting_network
            }
        val open =
            PendingIntent.getActivity(
                this,
                ID,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val pause =
            PendingIntent.getBroadcast(
                this,
                ID,
                Intent(this, DownloadPauseReceiver::class.java).setAction(PAUSE),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val percent = state.progressPercent
        val notification =
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.icon)
                .setContentTitle(state.listTitle ?: getString(R.string.download_channel_name))
                .setContentText(
                    if (percent == null) getString(text)
                    else
                        getString(
                            R.string.download_notification_progress_percent,
                            getString(text),
                            percent,
                        ),
                )
                .setProgress(100, percent ?: 0, percent == null)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(
                    Notification.Action.Builder(
                            Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                            getString(R.string.download_action_pause),
                            pause,
                        )
                        .build(),
                )
                .build()
        if (Build.VERSION.SDK_INT >= 34) {
            setNotification(params, ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        } else {
            manager.notify(ID, notification)
        }
    }
}

class DownloadPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != PAUSE) return
        val app = context.applicationContext as App
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(8_000) { app.engine.downloads.pauseActive() }
            } finally {
                pending.finish()
            }
        }
    }
}
