package org.vehicoule.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Downloads
import org.vehicoule.api.ItemId
import org.vehicoule.api.Preferences
import org.vehicoule.api.Storage
import org.vehicoule.api.UserList

internal val Download.active: Boolean
    get() =
        status == DownloadStatus.RUNNING ||
            status == DownloadStatus.WAITING ||
            status == DownloadStatus.WAITING_FOR_WIFI

// Groups include their members. The largest known remainder is a lower bound even when
// lists overlap. Without membership in states there is no safe sum.
internal fun estimatedRemainingBytes(states: Map<ItemId, Download>): Long? =
    states.values
        .maxOfOrNull {
            val total = it.totalBytes
            if (it.active && total != null) total - it.bytes else 0L
        }
        ?.takeIf { it > 0 }

internal data class JobKey(val userInitiated: Boolean, val mobileData: Boolean)

/** One instance per process. Android callbacks and the collector run on the main thread. */
internal class DownloadJobPlanner(
    private val userInitiated: Boolean,
    private val pending: () -> JobKey?,
    private val schedule: (JobKey, Long?) -> Boolean,
    private val cancel: () -> Unit,
) {
    private val finish = MutableStateFlow<(() -> Unit)?>(null)
    private var ready = false
    private var retired = false

    fun started(onFinish: () -> Unit) {
        retired = false
        finish.value = onFinish
    }

    fun stopped(states: Map<ItemId, Download>): Boolean {
        finish.value = null
        val retry = !ready || states.values.any { it.active }
        if (!retry) retired = true
        return retry
    }

    suspend fun watch(
        downloads: Downloads,
        settings: StateFlow<Preferences>,
        visible: StateFlow<Boolean>,
    ) {
        downloads.awaitSnapshot()
        ready = true
        val states = downloads.states
        // Only a change of work, network policy, visibility or run can cause a retry.
        combine(
                states.map { rows -> rows.values.any { it.active } }.distinctUntilChanged(),
                settings.map { it.downloadOnMobileData }.distinctUntilChanged(),
                visible,
                finish,
            ) { _, _, _, _ ->
            }
            .collect {
                val rows = states.value
                val end = finish.value
                if (rows.values.none { it.active }) {
                    if (end != null) {
                        finish.value = null
                        // jobFinished is asynchronous. A new request must replace the dying job.
                        retired = true
                        end()
                    } else if (!retired && pending() != null) {
                        cancel()
                        retired = true
                    }
                    return@collect
                }
                if (userInitiated && !visible.value) return@collect
                val key = JobKey(userInitiated, settings.value.downloadOnMobileData)
                if (!retired && pending() == key) return@collect
                try {
                    if (schedule(key, estimatedRemainingBytes(rows))) retired = false
                } catch (_: RuntimeException) {
                    // Android may reject the service, permission or quota. The engine keeps going.
                }
            }
    }
}

// LocalDownloads measures storage after reading the database, just before publishing the rows.
// Allow an empty database to settle only after that measurement, never time the database read.
internal suspend fun Downloads.awaitSnapshot(emptyGraceMs: Long = 2_000L) {
    if (states.value.isNotEmpty()) return
    combine(states, storage) { rows, space -> rows.isNotEmpty() || space != Storage() }.first { it }
    if (states.value.isEmpty()) withTimeoutOrNull(emptyGraceMs) { states.first { it.isNotEmpty() } }
}

internal suspend fun Downloads.pauseActive() {
    awaitSnapshot()
    val ids = states.value.filterValues { it.active }.keys
    if (ids.isEmpty()) return
    pause(ids)
    // pause queues a command. Keep the receiver alive until the engine has handled it.
    states.first { rows -> ids.none { rows[it]?.active == true } }
}

internal data class DownloadNotification(
    val phase: DownloadStatus? = null,
    val progressPercent: Int? = null,
    val listTitle: String? = null,
)

internal fun downloadNotification(
    states: Map<ItemId, Download>,
    lists: List<UserList> = emptyList(),
): DownloadNotification {
    val active = states.values.filter { it.active }
    val phase =
        when {
            active.isEmpty() -> return DownloadNotification()
            active.any { it.status == DownloadStatus.RUNNING } -> DownloadStatus.RUNNING
            active.any { it.status == DownloadStatus.WAITING_FOR_WIFI } ->
                DownloadStatus.WAITING_FOR_WIFI
            else -> DownloadStatus.WAITING
        }
    // A named list already includes finished tracks. Never guess which other rows belong to it.
    val list = lists.singleOrNull { states[it.id]?.active == true }
    val row = if (list != null) states[list.id] else active.singleOrNull()
    val percent =
        row?.totalBytes
            ?.takeIf { it > 0 }
            ?.let {
                (row.bytes.toDouble() * 100 / it).toInt().coerceIn(0, 100)
            }
    return DownloadNotification(phase, percent, list?.title)
}

internal suspend fun collectNotifications(
    updates: Flow<DownloadNotification>,
    granted: StateFlow<Boolean>,
    nowMs: () -> Long,
    waitMs: suspend (Long) -> Unit = ::delay,
    post: (DownloadNotification) -> Unit,
) {
    // The permission dialog can outlast the first update, even the only one for an unknown size.
    var last: Pair<DownloadNotification, Boolean>? = null
    var nextAt = 0L
    combine(updates, granted, ::Pair).distinctUntilChanged().collectLatest { update ->
        val next = update.first
        if (update == last || next.phase == null) return@collectLatest
        val wait = nextAt - nowMs()
        if (next.phase == last?.first?.phase && update.second == last?.second && wait > 0)
            waitMs(wait)
        post(next)
        last = update
        nextAt = nowMs() + 1_000
    }
}

internal fun firstDownload(
    sdk: Int,
    alreadyAsked: Boolean,
    granted: Boolean,
    markAsked: () -> Unit,
    ask: () -> Unit,
) {
    if (sdk < 33 || alreadyAsked) return
    markAsked()
    if (!granted) ask()
}
