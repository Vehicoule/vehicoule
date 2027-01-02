package org.vehicoule.engine.downloads

import kotlin.concurrent.Volatile
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.withLock
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.Talk
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.keep
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Role
import org.vehicoule.engine.sha256
import org.vehicoule.engine.unlessFull

/**
 * One item to download. Only the coroutine that decides changes it. [status] is what is written:
 * waiting for Wi-Fi is only [DownloadStatus.WAITING] there.
 */
internal class Row(
    val id: ItemId,
    var status: DownloadStatus,
    var problem: Problem?,
    var parts: List<Part>,
) {
    var tries = 0
    /** Moves its bytes now. */
    var job: Job? = null
    /** Waits before the next try. */
    var retry: Job? = null
    /** The file being written, and how large it may become. */
    var booked: Pair<String, Long>? = null
    /** Its cover was settled since the app started. */
    var dressed = false
    /** As written. Null when this was not read: only the player needs it. */
    var talk: List<Talk>? = null
    /** What the UI knows, which follows [bytes] from afar. */
    var shown = 0L

    val bytes: Long
        get() = parts.sumOf { it.bytes }

    val total: Long?
        get() =
            if (parts.isEmpty() || parts.any { it.total == null }) null
            else parts.sumOf { it.total ?: 0 }
}

/** One file of an item. [validator]: a strong ETag, or else the date of the last change. */
internal class Part(
    val position: Int,
    val name: String,
    val role: Role,
    val mime: String,
    val language: String?,
    val label: String?,
    var validator: String? = null,
    var total: Long? = null,
    /** Written once the file is whole, before it takes its [name]. */
    var sha256: String? = null,
) {
    val temporary
        get() = "$name.part"

    /** On the disk. */
    @Volatile var bytes = 0L

    /** Whole and under its own name. */
    @Volatile var finished = false
}

internal class Stored(val rows: Map<ItemId, Row>, val groups: Map<ItemId, List<ItemId>>)

/** Never a word of a plugin, and two items or two files never share one. */
internal fun fileName(item: ItemId, position: Int) = hash("${item.value}:$position")

internal fun coverName(address: String) = "cover-" + hash(address)

internal fun isCover(name: String) = name.startsWith("cover-")

private fun hash(text: String) = sha256(text.encodeToByteArray()).toHexString()

internal fun Tables.stored(existing: Map<ItemId, Row>? = null): Stored {
    val files =
        if (existing == null) downloadsQueries.files().executeAsList().groupBy { it.item_id }
        else emptyMap()
    val rows =
        downloadsQueries.downloads().executeAsList().associateBy({ ItemId(it.item_id) }) { row ->
            val id = ItemId(row.item_id)
            existing?.get(id)
                ?: Row(
                    id,
                    when (val status = DownloadStatus.valueOf(row.status.uppercase())) {
                        DownloadStatus.PAUSED,
                        DownloadStatus.DONE,
                        DownloadStatus.FAILED -> status
                        else -> DownloadStatus.WAITING
                    },
                    row.problem?.let { Problem.valueOf(it.uppercase()) },
                    files[row.item_id].orEmpty().map {
                        Part(
                            it.position.toInt(),
                            it.name,
                            Role.valueOf(it.role.uppercase()),
                            it.mime,
                            it.language,
                            it.label,
                            it.etag,
                            it.bytes,
                            it.sha256,
                        )
                    },
                )
        }
    val reasons =
        downloadsQueries.reasons().executeAsList().groupBy({ it.owner_id }, { ItemId(it.item_id) })
    val groups =
        downloadsQueries.groups().executeAsList().associate {
            ItemId(it) to reasons[it].orEmpty()
        }
    return Stored(rows, groups)
}

/**
 * [group] is null for an item wanted for itself. Twice adds nothing, nor what joined an album
 * since. What a folder already has of a group is not downloaded: [follow] adds the rest.
 */
internal fun Tables.want(group: Item?, items: List<Item>, now: Long) {
    val owner = group?.let { keep(it).value }
    if (owner != null) {
        if (owner in downloadsQueries.groups().executeAsList()) return
        downloadsQueries.addGroup(owner)
    }
    for ((position, item) in items.withIndex()) {
        val id = keep(item).value
        if (owner == null) downloadsQueries.add(id, now)
        downloadsQueries.addReason(id, owner ?: id, position.toLong())
    }
}

internal fun Tables.release(ids: Set<ItemId>) {
    for (id in ids.map { it.value }) {
        downloadsQueries.skipEntries(id)
        downloadsQueries.release(id)
        downloadsQueries.releaseGroup(id)
        downloadsQueries.forgetSkips(id)
    }
}

/**
 * Lists stay complete, and what nothing wants any more goes. It only looks at how things are now,
 * so it can be done again after a crash.
 */
internal fun Tables.follow(now: Long) {
    downloadsQueries.run {
        addListReasons()
        removeListReasons()
        removeEmptyGroups()
        removeHeld()
        addMissing(now)
        removeUnwanted()
    }
}

/** When to [follow] again. A scan writes files hundreds of times: only its end counts. */
internal fun Database.groupChanges(): Flow<Unit> =
    merge(
            changes("user_list", "user_list_entry", "merged").map {},
            changes("file").map { scanOrRestore.withLock {} },
        )
        .conflate()

internal fun Tables.writeParts(row: Row, parts: List<Part>) {
    downloadsQueries.clearFiles(row.id.value)
    for (part in parts) downloadsQueries.addFile(
        row.id.value,
        part.position.toLong(),
        part.name,
        part.role.name.lowercase(),
        part.mime,
        part.language,
        part.label,
        part.validator,
        part.total,
        part.sha256,
    )
}

internal fun Tables.writeTalk(row: Row, talk: List<Talk>) {
    downloadsQueries.clearTalk(row.id.value)
    for (part in talk) downloadsQueries.addTalk(row.id.value, part.fromMs, part.toMs)
}

/** Written first: when that fails, the memory still says what the row says. */
internal suspend fun Database.describe(
    row: Row,
    part: Part,
    validator: String?,
    total: Long?,
    sha256: String?,
) {
    use {
        downloadsQueries.describeFile(
            validator,
            total,
            sha256,
            row.id.value,
            part.position.toLong(),
        )
    }
    part.validator = validator
    part.total = total
    part.sha256 = sha256
}

internal suspend fun OwnFiles.erase(part: Part) {
    delete(part.name)
    delete(part.temporary)
    part.bytes = 0
}

/** Those already there stay, when they are of the same nature at the same place. */
internal fun Row.partsFor(chosen: List<OpenedFile>): List<Part> = chosen.mapIndexed { i, file ->
    parts.getOrNull(i)?.takeIf { it.role == file.role && it.mime == file.mime }
        ?: Part(
            i,
            fileName(id, i),
            file.role,
            file.mime,
            file.language,
            file.label,
            total = file.bytes,
        )
}

/** Render waiting rows according to the network. Most rows stay identical between updates. */
internal fun Row.download(connection: Connection, allowed: Boolean, before: Download?): Download {
    val waiting = status == DownloadStatus.WAITING
    val offline = connection == Connection.NONE
    val phase = if (waiting && !offline && !allowed) DownloadStatus.WAITING_FOR_WIFI else status
    val why = if (waiting && offline) Problem.OFFLINE else problem
    val size = total
    if (
        before?.status == phase &&
            before.bytes == shown &&
            before.totalBytes == size &&
            before.problem == why
    )
        return before
    return Download(phase, shown, size, why)
}

/** What works now says more than what waits for its turn. */
private fun DownloadStatus.priority() =
    when (this) {
        DownloadStatus.RUNNING -> 0
        DownloadStatus.WAITING_FOR_WIFI -> 1
        DownloadStatus.WAITING -> 2
        DownloadStatus.PAUSED -> 3
        DownloadStatus.FAILED -> 4
        DownloadStatus.DONE -> 5
    }

/** A member without a download is in a folder of the user. */
internal fun together(members: List<ItemId>, items: Map<ItemId, Download>): Download {
    var least: Download? = null
    var bytes = 0L
    var total = 0L
    var known = true
    var done = 0
    for (id in members) {
        val item = items[id]
        if (item == null) {
            done++
            continue
        }
        if (least == null || item.status.priority() < least.status.priority()) least = item
        if (item.status == DownloadStatus.DONE) done++
        bytes += item.bytes
        val size = item.totalBytes
        if (size == null) known = false else total += size
    }
    return Download(
        least?.status ?: DownloadStatus.DONE,
        bytes,
        total.takeIf { known },
        least?.problem,
        done,
        members.size,
    )
}

/** For what may fail without harm. */
internal suspend inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
    }
}

/** A finished row with a lost file goes back in the queue. */
internal fun Row.restore(sizes: Map<String, Long>): Boolean {
    val done = status == DownloadStatus.DONE
    for (part in parts) {
        val named = sizes[part.name]
        part.finished = done && part.sha256 != null && named != null && named == part.total
        part.bytes =
            if (part.finished) named ?: 0
            else sizes[part.temporary] ?: named?.takeIf { part.sha256 != null } ?: 0
    }
    shown = bytes
    return done && (parts.isEmpty() || parts.any { !it.finished })
}

/** False when the disk is so full that it could not be written: then only the memory knows. */
internal suspend fun Database.mark(
    now: () -> Long,
    marked: List<Row>,
    status: DownloadStatus,
    problem: Problem? = null,
): Boolean {
    val changed = marked.filter { it.status != status || it.problem != problem }
    if (changed.isEmpty()) return true
    for (row in changed) {
        row.status = status
        row.problem = problem
    }
    return unlessFull {
        use {
            for (batch in changed.chunked(500)) downloadsQueries.mark(
                status.name.lowercase(),
                problem?.name?.lowercase(),
                now(),
                batch.map { it.id.value },
            )
        }
    } != null
}

/** A write may have reached disk just as it was cancelled. */
internal suspend fun Row.measure(files: OwnFiles) {
    for (part in parts) {
        part.bytes =
            (if (!part.finished) files.size(part.temporary) else null)
                ?: (if (part.sha256 != null) files.size(part.name) else null)
                ?: 0
    }
    shown = bytes
}

/** One sample per growing file, so a byte cannot be both written and reserved. */
internal fun roomLeft(
    rows: Collection<Row>,
    limitBytes: Long?,
    otherBytes: Long,
    free: Long,
    except: Row? = null,
): Long {
    var limit = (limitBytes ?: Long.MAX_VALUE) - otherBytes
    var left = free
    for (row in rows) {
        val booking = row.booked?.takeUnless { row === except }
        var reserved = booking?.second ?: 0L
        for (part in row.parts) {
            val bytes = part.bytes
            limit -= bytes
            if (booking != null && part.temporary == booking.first)
                reserved = (reserved - bytes).coerceAtLeast(0)
        }
        left -= reserved
        limit -= reserved
    }
    return minOf(limit, left)
}

internal const val AT_ONCE = 2

/** What downloads leave to the device. */
internal const val KEPT_FREE = 200_000_000L

/** Between two asks of a plugin or a server that wants fewer. */
internal const val BUSY_MS = 30_000L

/** After each try but the fifth. */
internal val waits = listOf(2_000L, 8_000L, 30_000L, 120_000L)

/** What it holds is being read, or a pause stopped that. */
internal fun opening(isRead: Boolean) =
    Download(if (isRead) DownloadStatus.WAITING else DownloadStatus.PAUSED)

/** Of what has no row: nothing of it came. */
internal fun unopened(why: Problem) =
    Download(
        if (why == Problem.NO_SPACE) DownloadStatus.PAUSED else DownloadStatus.FAILED,
        problem = why,
    )
