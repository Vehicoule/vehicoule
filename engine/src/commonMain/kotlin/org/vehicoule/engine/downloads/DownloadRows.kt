package org.vehicoule.engine.downloads

import kotlin.concurrent.Volatile
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Problem
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Database
import org.vehicoule.engine.DiskFull
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.keep
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Role
import org.vehicoule.engine.sha256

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
    /** Its cover and lyrics were asked once since the app started. */
    var dressed = false
    /** What the UI knows, which follows [bytes] from afar. */
    var shown = 0L
    /** What [bytes] was when the folder was last measured. */
    var measured = 0L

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

internal class Stored(val rows: List<Row>, val groups: Map<ItemId, List<ItemId>>)

/** Never a word of a plugin, and two items or two files never share one. */
internal fun fileName(item: ItemId, position: Int) = hash("${item.value}:$position")

internal fun coverName(address: String) = "cover-" + hash(address)

internal fun isCover(name: String) = name.startsWith("cover-")

private fun hash(text: String) = sha256(text.encodeToByteArray()).toHexString()

internal fun Tables.stored(): Stored {
    val files = downloadsQueries.files().executeAsList().groupBy { it.item_id }
    val rows =
        downloadsQueries.downloads().executeAsList().map { row ->
            Row(
                ItemId(row.item_id),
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
 * since.
 */
internal fun Tables.want(group: Item?, items: List<Item>, now: Long) {
    val owner = group?.let { keep(it).value }
    if (owner != null) {
        if (owner in downloadsQueries.groups().executeAsList()) return
        downloadsQueries.addGroup(owner)
    }
    for (item in items) {
        val id = keep(item).value
        downloadsQueries.add(id, now)
        downloadsQueries.addReason(id, owner ?: id)
    }
}

internal fun Tables.release(ids: Set<ItemId>) {
    for (id in ids.map { it.value }) {
        downloadsQueries.skipEntries(id)
        downloadsQueries.release(id)
        downloadsQueries.releaseGroup(id)
    }
}

/**
 * Lists stay complete, and what nothing wants any more goes. It only looks at how things are now,
 * so it can be done again after a crash.
 */
internal fun Tables.follow(now: Long) {
    for ((owner, item) in downloadsQueries.joined().executeAsList()) {
        downloadsQueries.add(item, now)
        downloadsQueries.addReason(item, owner)
    }
    for ((item, owner) in downloadsQueries.left().executeAsList()) downloadsQueries.removeReason(
        item,
        owner,
    )
    for (owner in downloadsQueries.emptyGroups().executeAsList()) downloadsQueries.releaseGroup(
        owner,
    )
    for (item in downloadsQueries.unwanted().executeAsList()) downloadsQueries.remove(item)
    downloadsQueries.forgetSkips()
}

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

/** What the UI sees, with what the network allows now. */
internal fun Row.download(connection: Connection, allowed: Boolean): Download {
    val (shownStatus, why) =
        when {
            status != DownloadStatus.WAITING -> status to problem
            connection == Connection.NONE -> DownloadStatus.WAITING to Problem.OFFLINE
            !allowed -> DownloadStatus.WAITING_FOR_WIFI to null
            else -> DownloadStatus.WAITING to null
        }
    return Download(shownStatus, shown, total, why)
}

/**
 * From the one that is furthest from the end: a failed member never lets the group say it is done.
 */
private val leastFirst =
    listOf(
        DownloadStatus.FAILED,
        DownloadStatus.PAUSED,
        DownloadStatus.WAITING_FOR_WIFI,
        DownloadStatus.WAITING,
        DownloadStatus.RUNNING,
        DownloadStatus.DONE,
    )

internal fun together(members: List<Download>): Download {
    val least =
        members.minByOrNull { leastFirst.indexOf(it.status) }
            ?: return Download(DownloadStatus.DONE, 0, 0)
    val total =
        if (members.any { it.totalBytes == null }) null else members.sumOf { it.totalBytes ?: 0 }
    return Download(least.status, members.sumOf { it.bytes }, total, least.problem)
}

/** The disk may also fill under SQLite, which only says so in its message. */
internal fun Throwable.isDiskFull() =
    this is DiskFull || message.orEmpty().contains("disk is full", ignoreCase = true)

/** Null when the disk is full. */
internal suspend fun <T : Any> unlessFull(write: suspend () -> T): T? =
    try {
        write()
    } catch (e: RuntimeException) {
        if (!e.isDiskFull()) throw e
        null
    }

/** For what may fail without harm. */
internal suspend inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
    }
}
