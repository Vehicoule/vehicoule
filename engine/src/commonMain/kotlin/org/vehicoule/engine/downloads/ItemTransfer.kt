package org.vehicoule.engine.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request
import org.vehicoule.engine.isDiskFull
import org.vehicoule.engine.online.LocalOnline
import org.vehicoule.engine.online.OpenedBy
import org.vehicoule.engine.online.bestAudio
import org.vehicoule.engine.plugins.FetchTimeout
import org.vehicoule.engine.plugins.Opened
import org.vehicoule.engine.plugins.OpenedFile
import org.vehicoule.engine.plugins.Role
import org.vehicoule.engine.plugins.readBounded

/** [final]: another try would only find the same. */
internal class DownloadFailed(
    val problem: Problem,
    val final: Boolean = false,
    val retryMs: Long? = null,
) : Exception()

/** The address no longer works. */
private class Expired : Exception()

/** A long list is not asked for all at once: a server could take us for a robot. */
internal class Pace(private val now: () -> Long) {
    private val turn = Mutex()
    private var lastMs = -EVERY_MS

    suspend fun awaitTurn() = turn.withLock {
        delay((lastMs + EVERY_MS - now()).coerceIn(0, EVERY_MS))
        lastMs = now()
    }

    private companion object {
        const val EVERY_MS = 3_000L
    }
}

/** One try for one item: moves its bytes, and asks [owner] for everything else. */
internal class ItemTransfer(private val owner: LocalDownloads, private val row: Row) {
    private val files = owner.files
    // Even a weak tag can tell us that two pieces differ. Never use it to resume.
    private var pieceTag: String? = null

    /** Null once every file is whole, under its own name. */
    suspend fun run(): DownloadFailed? =
        try {
            move()
            null
        } catch (e: DownloadFailed) {
            e
        } catch (e: Exception) {
            // One that comes from elsewhere, a time limit for instance, does not stop this one.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            DownloadFailed(if (e.isDiskFull()) Problem.NO_SPACE else Problem.UNAVAILABLE)
        }

    private suspend fun move() {
        // The app was closed between the last byte and the end: no need of the network.
        if (row.parts.isNotEmpty() && row.parts.all { it.sha256 != null && whole(it) }) return
        val item = owner.item(row)
        var renewed = 0
        while (true) {
            // What failed or expired has its own wait.
            if (renewed == 0 && row.tries == 0) owner.pace.awaitTurn()
            val (opened, http) = open(item, fresh = renewed > 0 || row.tries > 0)
            val chosen = checkNotNull(toDownload(item, opened))
            val parts = owner.plan(row, chosen)
            if (item.kind == Kind.TRACK) {
                if (!row.dressed) row.dressed = cover(item, http)
                quietly {
                    val _ =
                        (owner.online as? LocalOnline)?.lyrics(item, background = true)
                            ?: owner.online.lyrics(item)
                }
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

    private suspend fun open(item: Item, fresh: Boolean): OpenedBy {
        val timeout = FetchTimeout()
        val answer =
            withContext(timeout) {
                owner.opener.open(item, fresh, background = true) { toDownload(item, it) != null }
            }
        return when (answer) {
            is Answer.Ok -> answer.value
            is Answer.Failed -> {
                val gone =
                    answer.problem == Problem.NOT_FOUND || answer.problem == Problem.UNAVAILABLE
                throw DownloadFailed(answer.problem, gone && !timeout.observed)
            }
        }
    }

    /** Whether the file was already whole, whatever name the last stop left it under. */
    private suspend fun whole(part: Part): Boolean {
        val sha256 = part.sha256
        if (part.finished && files.size(part.name) == part.total) return true
        part.finished = false
        if (sha256 == null) return false
        if (files.sha256(part.name) != sha256) {
            if (files.sha256(part.temporary) != sha256) {
                owner.forget(row, part)
                return false
            }
            files.rename(part.temporary, part.name)
        }
        part.bytes = checkNotNull(part.total)
        part.finished = true
        return true
    }

    private suspend fun fetch(part: Part, file: OpenedFile, http: Http) {
        pieceTag = null
        // A crash at the advertised size may have hidden extra bytes or a failed last read.
        val _ = owner.book(row, part.temporary, file.bytes ?: 0)
        val from =
            if (part.validator != null && part.bytes < (part.total ?: Long.MAX_VALUE)) part.bytes
            else 0L
        if (!ask(part, file, http, from) && (from == 0L || !ask(part, file, http, 0))) failed()
        while (part.bytes < (part.total ?: 0)) {
            // With no sure mark of its version, only a single answer is sure to hold one file.
            val marked = part.validator != null
            if (!ask(part, file, http, if (marked) part.bytes else 0, inPieces = marked)) {
                owner.forget(row, part)
                failed()
            }
        }
        val size = part.bytes
        if (files.size(part.temporary) != size) failed()
        owner.seal(row, part, size, files.sha256(part.temporary) ?: failed())
        files.rename(part.temporary, part.name)
        part.finished = true
    }

    /** False when what is there cannot be continued. */
    private suspend fun ask(
        part: Part,
        file: OpenedFile,
        http: Http,
        from: Long,
        inPieces: Boolean = true,
    ): Boolean {
        val end = from + PIECE
        val isPiece = inPieces && end < (file.bytes ?: part.total ?: 0)
        val headers = buildMap {
            putAll(file.headers.filterKeys { it.lowercase() !in ownHeaders })
            put("Accept-Encoding", "identity")
            put("Range", if (isPiece) "bytes=$from-${end - 1}" else "bytes=$from-")
            if (from > 0) part.validator?.let { put("If-Range", it) }
        }
        return http.send(Request(file.url, headers = headers)).use { reply ->
            if (reply.status in expired) throw Expired()
            if (reply.status == 429) {
                val seconds =
                    reply.headers["retry-after"]?.toLongOrNull()?.takeIf {
                        it in 1..Long.MAX_VALUE / 1000
                    }
                throw DownloadFailed(Problem.TOO_MANY_REQUESTS, retryMs = seconds?.times(1000))
            }
            if (reply.status == 416) return false
            val length =
                reply.headers["content-length"]?.let {
                    it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: failed()
                }
            val encoding = reply.headers["content-encoding"]
            when {
                encoding != null && !encoding.equals("identity", ignoreCase = true) -> failed()
                reply.status == 200 -> {
                    if ("content-range" in reply.headers) failed()
                    val expected =
                        file.bytes
                            ?: part.total?.takeIf {
                                from > 0 &&
                                    part.validator != null &&
                                    validator(reply, null) == part.validator
                            }
                    if (expected != null && length != null && expected != length)
                        if (file.bytes == null) return false else failed()
                    save(part, reply, 0, length ?: expected)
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
                    val stop = if (isPiece) minOf(end, total) else total
                    if (first != from || first > last || last != stop - 1 || !same) return false
                    val tag = reply.headers["etag"]
                    if (from > 0 && pieceTag != null && pieceTag != tag) return false
                    pieceTag = tag
                    if (file.bytes != null && file.bytes != total) failed()
                    if (length != null && length != last - first + 1) failed()
                    save(part, reply, from, total, stop)
                    true
                }
                else -> failed()
            }
        }
    }

    /** [stop] is where this reply ends, [total] where the file does. */
    private suspend fun save(
        part: Part,
        reply: Reply,
        start: Long,
        total: Long?,
        stop: Long? = total,
    ) {
        var end = start
        var allowed = room(part, start, total)
        var tooLong = false
        files.write(part.temporary, start).use { out ->
            if (start == 0L) {
                // What was there must be gone for good before the row speaks about something else.
                if (part.bytes > 0) out.sync()
                part.bytes = 0
            }
            if (start == 0L || part.total == null)
                owner.describe(row, part, validator(reply, total), total)
            while (true) {
                val piece = reply.read() ?: break
                tooLong = stop != null && end + piece.size > stop
                if (tooLong) break
                if (piece.isEmpty()) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
                if (end + piece.size > allowed) allowed = room(part, end + piece.size, total)
                out.write(piece)
                end += piece.size
                part.bytes = end
                owner.progress()
            }
            if (!tooLong) out.sync()
        }
        if (tooLong) {
            files.write(part.temporary).close()
            part.bytes = 0
        }
        if (tooLong || end == 0L || stop != null && end < stop) failed()
    }

    /** How far to write before asking again: the disk also fills from elsewhere. */
    private suspend fun room(part: Part, end: Long, total: Long?): Long =
        if (total == null) owner.book(row, part.temporary, end, end + STEP)
        else {
            val _ = owner.book(row, part.temporary, total)
            end + STEP
        }

    /** False when a transient failure should be tried again on a later attempt. */
    private suspend fun cover(item: Item, http: Http): Boolean {
        val address = item.cover?.large?.takeIf { it.startsWith("https://") } ?: return true
        val name = coverName(address)
        val temporary = "$name.part"
        return owner.covers.withLock {
            if (files.size(name) != null) return@withLock true
            val bytes =
                try {
                    http.send(Request(address)).use { reply ->
                        val text = reply.headers["content-type"].orEmpty().startsWith("text/")
                        val length = reply.headers["content-length"]?.toLongOrNull()
                        if (reply.status != 200 || text || (length ?: 0) > MAX_COVER)
                            return@withLock true
                        readBounded(reply, MAX_COVER)?.takeIf {
                            length == null || it.size.toLong() == length
                        }
                    }
                } catch (e: HttpFailed) {
                    return@withLock e.reason == HttpFailed.Reason.BLOCKED
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    return@withLock false
                }
            if (bytes == null || bytes.isEmpty()) return@withLock true
            val _ = owner.book(row, temporary, bytes.size.toLong())
            try {
                files.write(temporary).use {
                    it.write(bytes)
                    it.sync()
                }
                owner.keepCover(row, name, bytes.size.toLong())
                true
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                quietly { files.delete(temporary) }
                owner.unbook(row)
                if (e.isDiskFull()) throw e
                false
            }
        }
    }

    private companion object {
        const val MAX_RENEWALS = 2
        const val MAX_COVER = 5 * 1024 * 1024
        /** Booked at once when the size is unknown. */
        const val STEP = 1024L * 1024
        /** Some servers slow down to the speed of playback for a longer answer. */
        const val PIECE = 10L * 1024 * 1024
        val expired = setOf(401, 403, 410)
        val ownHeaders = setOf("accept-encoding", "range", "if-range")
        val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
    }
}

private fun failed(): Nothing = throw DownloadFailed(Problem.UNAVAILABLE)

/** What proves that the rest belongs to the same file: a date only does with the size. */
private fun validator(reply: Reply, total: Long?): String? =
    reply.headers["etag"]?.takeIf(strongTag::matches)
        ?: reply.headers["last-modified"]?.takeIf { total != null && it.isNotBlank() }

private val strongTag = Regex("\"[^\"\\x00-\\x20\\x7f]*\"")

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
