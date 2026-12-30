package org.vehicoule.engine.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.online.OpenedBy
import org.vehicoule.engine.online.bestAudio
import org.vehicoule.engine.plugins.Opened
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Role
import org.vehicoule.engine.plugins.readBounded

/** [final]: another try would only find the same. */
internal class DownloadFailed(val problem: Problem, val final: Boolean = false) : Exception()

/** The address no longer works. */
private class Expired : Exception()

/** One try for one item: moves its bytes, and asks [owner] for everything else. */
internal class ItemTransfer(private val owner: LocalDownloads, private val row: Row) {
    private val files = owner.files
    private var showing: Job? = null

    /** Null once every file is whole, under its own name. */
    suspend fun run(): DownloadFailed? =
        try {
            coroutineScope {
                try {
                    move()
                } finally {
                    showing?.cancel()
                }
            }
            null
        } catch (e: DownloadFailed) {
            e
        } catch (e: Exception) {
            // One that comes from elsewhere, a time limit for instance, does not stop this one.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            DownloadFailed(if (e.isDiskFull()) Problem.NO_SPACE else Problem.UNAVAILABLE)
        }

    private suspend fun CoroutineScope.move() {
        // The app was closed between the last byte and the end: no need of the network.
        if (row.parts.isNotEmpty() && row.parts.all { it.sha256 != null && whole(it) }) return
        val item = owner.item(row)
        var renewed = 0
        while (true) {
            val (opened, http) = open(item)
            val chosen = checkNotNull(toDownload(item, opened))
            val parts = owner.plan(row, chosen)
            if (!row.dressed && item.kind == Kind.TRACK) {
                quietly { cover(item, http) }
                quietly {
                    val _ = owner.online.lyrics(item)
                }
                row.dressed = true
            }
            try {
                for ((part, file) in parts.zip(chosen)) {
                    if (whole(part)) continue
                    fetch(part, file, http)
                    renewed = 0
                }
                return
            } catch (_: Expired) {
                if (++renewed > MAX_RENEWALS) throw DownloadFailed(Problem.UNAVAILABLE)
            }
        }
    }

    private suspend fun open(item: Item): OpenedBy =
        when (
            val answer = owner.opener.open(item, background = true) { toDownload(item, it) != null }
        ) {
            is Answer.Ok -> answer.value
            is Answer.Failed -> {
                val gone =
                    answer.problem == Problem.NOT_FOUND || answer.problem == Problem.UNAVAILABLE
                throw DownloadFailed(answer.problem, gone)
            }
        }

    /** Whether the file was already whole, whatever name the last stop left it under. */
    private suspend fun whole(part: Part): Boolean {
        val sha256 = part.sha256
        if (part.finished || sha256 == null) return part.finished
        if (files.sha256(part.name) != sha256) {
            if (files.sha256(part.temporary) != sha256) {
                owner.forget(row, part)
                return false
            }
            files.rename(part.temporary, part.name)
        }
        part.finished = true
        return true
    }

    private suspend fun CoroutineScope.fetch(part: Part, file: OpenedFile, http: Http) {
        if (part.bytes > 0 && part.bytes == part.total) {
            // Stopped after the last byte, maybe before it was really on the disk.
            files.write(part.temporary, part.bytes).use { it.sync() }
        } else {
            val _ = owner.book(row, part.temporary, file.bytes ?: 0)
            val from = if (part.validator == null) 0 else part.bytes
            if (!ask(part, file, http, from) && (from == 0L || !ask(part, file, http, 0))) failed()
        }
        val size = part.bytes
        if (files.list()[part.temporary] != size) failed()
        owner.seal(row, part, size, files.sha256(part.temporary) ?: failed())
        files.rename(part.temporary, part.name)
        part.finished = true
    }

    /** False when what is there cannot be continued. */
    private suspend fun CoroutineScope.ask(
        part: Part,
        file: OpenedFile,
        http: Http,
        from: Long,
    ): Boolean {
        val headers = buildMap {
            putAll(file.headers.filterKeys { it.lowercase() !in ownHeaders })
            put("Accept-Encoding", "identity")
            put("Range", "bytes=$from-")
            if (from > 0) part.validator?.let { put("If-Range", it) }
        }
        return http.send(Request(file.url, headers = headers)).use { reply ->
            val length = reply.headers["content-length"]?.toLongOrNull()
            val encoding = reply.headers["content-encoding"]
            when {
                reply.status in expired -> throw Expired()
                reply.status == 429 -> throw DownloadFailed(Problem.TOO_MANY_REQUESTS)
                reply.status == 416 -> false
                encoding != null && !encoding.equals("identity", ignoreCase = true) -> failed()
                reply.status == 200 -> {
                    save(part, reply, 0, length)
                    true
                }
                reply.status == 206 -> {
                    val range = reply.headers["content-range"]?.let(contentRange::matchEntire)
                    val (first, last, total) =
                        range?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: return false }
                            ?: return false
                    val same =
                        from == 0L ||
                            validator(reply, total) == part.validator &&
                                (part.total == null || part.total == total)
                    if (first != from || !same) return false
                    if (length != null && length != last - first + 1) failed()
                    save(part, reply, from, total)
                    true
                }
                else -> failed()
            }
        }
    }

    private suspend fun CoroutineScope.save(part: Part, reply: Reply, start: Long, total: Long?) {
        var end = start
        var allowed = room(part, start, total)
        var tooLong = false
        files.write(part.temporary, start).use { out ->
            if (start == 0L) {
                // What was there must be gone for good before the row speaks about something else.
                if (part.bytes > 0) out.sync()
                part.bytes = 0
                owner.describe(row, part, validator(reply, total), total)
            }
            while (true) {
                val piece = reply.read() ?: break
                tooLong = total != null && end + piece.size > total
                if (tooLong) break
                if (piece.isEmpty()) continue
                if (end + piece.size > allowed) allowed = room(part, end + piece.size, total)
                out.write(piece)
                end += piece.size
                part.bytes = end
                show()
            }
            if (!tooLong) out.sync()
        }
        if (tooLong) files.write(part.temporary).close()
        if (tooLong || end == 0L || total != null && end < total) failed()
    }

    /** How far to write before asking again: the disk also fills from elsewhere. */
    private suspend fun room(part: Part, end: Long, total: Long?): Long =
        if (total == null) owner.book(row, part.temporary, end, end + STEP)
        else {
            val _ = owner.book(row, part.temporary, total)
            end + CHECK
        }

    /** At most four times a second, and the last bytes before a silence are not forgotten. */
    private fun CoroutineScope.show() {
        if (showing?.isActive == true) return
        showing = launch {
            delay(SHOW_MS)
            owner.show(row)
        }
    }

    private suspend fun cover(item: Item, http: Http) {
        val address = item.cover?.large?.takeIf { it.startsWith("https://") } ?: return
        val name = coverName(address)
        val temporary = "$name.part"
        owner.covers.withLock {
            if (name in files.list()) return
            val bytes =
                http.send(Request(address)).use { reply ->
                    val text = reply.headers["content-type"].orEmpty().startsWith("text/")
                    if (reply.status != 200 || text) null else readBounded(reply, MAX_COVER)
                }
            if (bytes == null || bytes.isEmpty()) return
            val _ = owner.book(row, temporary, bytes.size.toLong())
            try {
                files.write(temporary).use {
                    it.write(bytes)
                    it.sync()
                }
                files.rename(temporary, name)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                files.delete(temporary)
                throw e
            }
        }
    }

    private companion object {
        const val SHOW_MS = 250L
        const val MAX_RENEWALS = 2
        const val MAX_COVER = 5 * 1024 * 1024
        const val CHECK = 16L * 1024 * 1024
        /** Booked at once when the size is unknown. */
        const val STEP = 1024L * 1024
        val expired = setOf(401, 403, 410)
        val ownHeaders = setOf("accept-encoding", "range", "if-range")
        val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
    }
}

private fun failed(): Nothing = throw DownloadFailed(Problem.UNAVAILABLE)

/** What proves that the rest belongs to the same file: a date only does with the size. */
private fun validator(reply: Reply, total: Long?): String? =
    reply.headers["etag"]?.takeIf { it.startsWith('"') }
        ?: reply.headers["last-modified"]?.takeIf { total != null }

/** Null when something is missing, or only comes in segments. */
internal fun toDownload(item: Item, opened: Opened): List<OpenedFile>? {
    val whole = opened.copy(files = opened.files.filterNot(::isSegmented))
    fun all(role: Role) = whole.files.filter { it.role == role }
    fun best(role: Role) =
        all(role).maxWithOrNull(compareBy({ it.height ?: 0 }, { it.bitrate ?: 0 }))
    val chosen =
        when (item.universe) {
            Universe.MUSIC -> listOfNotNull(bestAudio(whole))
            Universe.BOOKS -> all(Role.DOCUMENT).ifEmpty { all(Role.PAGE) }
            Universe.VIDEO -> {
                val media = best(Role.MEDIA)
                val video = best(Role.VIDEO)
                val audio = best(Role.AUDIO)
                val silent = audio == null && opened.files.any { it.role == Role.AUDIO }
                when {
                    media != null -> listOf(media) + all(Role.SUBTITLE)
                    video == null || silent -> emptyList()
                    else -> listOfNotNull(video, audio) + all(Role.SUBTITLE)
                }
            }
        }
    return chosen.ifEmpty { null }
}

/** HLS and DASH. */
private fun isSegmented(file: OpenedFile): Boolean {
    val mime = file.mime.lowercase()
    return "mpegurl" in mime || "dash+xml" in mime
}
