package org.vehicoule.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.Problem

/**
 * What the engine needs from the system. Written once for Android, once for desktop, and once as a
 * fake for tests.
 */
class Device(
    val http: Http,
    val network: Network,
    val folders: Folders,
    val files: OwnFiles,
    val sound: Sound,
    /** Separate from downloads. A device without this folder cannot restore. */
    val backups: OwnFiles? = null,
    /** Where [folders] keeps its pictures. */
    val covers: OwnFiles? = null,
)

/** What connects the device now. */
interface Network {
    val connection: StateFlow<Connection>
}

enum class Connection {
    NONE,
    /** Mobile data, or a Wi-Fi that counts what it carries. */
    METERED,
    FREE,
}

/**
 * One folder of the app that nobody else reads. A name is ours, made of letters, digits, `.`, `-`
 * and `_`: never what a plugin or a file said.
 */
interface OwnFiles {
    /** Every name with its size in bytes. */
    suspend fun list(): Map<String, Long>

    /** Size of one file, or null when it is gone. */
    suspend fun size(name: String): Long?

    /** Writes from [from] on. What was there after is lost, and [from] cannot be past the end. */
    suspend fun write(name: String, from: Long = 0): Writing

    /** Null when it is not there. */
    suspend fun read(name: String): ByteArray?

    /** Of the whole file, in hexadecimal. Null when it is not there. */
    suspend fun sha256(name: String): String?

    /** All or nothing, takes the place of [to], and is still true after a power cut. */
    suspend fun rename(from: String, to: String)

    /** Nothing happens when it is not there. */
    suspend fun delete(name: String)

    /** What is left on the disk. */
    suspend fun freeBytes(): Long

    /** What [Sound] opens. */
    fun location(name: String): String
}

interface Writing : AutoCloseable {
    /** Throws [DiskFull]. */
    suspend fun write(bytes: ByteArray)

    /** What was written is really on the disk when it returns. */
    suspend fun sync()
}

class DiskFull(cause: Throwable? = null) : Exception(cause)

/** The disk may also fill under SQLite or the system, which only says so in its message. */
internal fun Throwable.isDiskFull(): Boolean {
    if (this is DiskFull) return true
    val text = message ?: return false
    return diskFullWords.any { text.contains(it, ignoreCase = true) }
}

private val diskFullWords = listOf("disk is full", "no space", "not enough space", "quota")

/** Null when the disk is full. */
internal suspend fun <T : Any> unlessFull(write: suspend () -> T): T? =
    try {
        write()
    } catch (e: Exception) {
        if (!e.isDiskFull()) throw e
        null
    }

/** For what the user asked: a full disk is an answer. */
internal suspend fun <T : Any> written(write: suspend () -> T): Answer<T> =
    unlessFull(write)?.let { Answer.Ok(it) } ?: Answer.Failed(Problem.NO_SPACE)

/**
 * The engine already decided that this address may be contacted. The adapter only refuses private
 * network addresses, known once the name is resolved.
 */
interface Http {
    /**
     * Follows no redirect, and repeats only a GET sent on a connection that was already closed.
     * Every status is a [Reply]; throws [HttpFailed] when there is none. The caller closes the
     * reply, read to the end or not.
     */
    suspend fun send(request: Request): Reply
}

class Request(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val timeoutMs: Long = 15_000,
)

interface Reply : AutoCloseable {
    val status: Int

    /** Names in lower case. */
    val headers: Map<String, String>

    /** Another piece of the body, null at the end. Throws [HttpFailed] when it is cut. */
    suspend fun read(): ByteArray?
}

class HttpFailed(val reason: Reason, cause: Throwable? = null) : Exception(cause) {
    enum class Reason {
        OFFLINE,
        TIMEOUT,
        /** An address that must not be contacted. */
        BLOCKED,
        FAILED,
    }
}

/** The folders the user picked. */
interface Folders {
    /** Throws [FolderLost] when the folder itself cannot be opened. */
    suspend fun list(folder: String): Listing

    suspend fun tags(file: FoundFile): Tags

    /**
     * The picture inside the file, or the one lying next to it, kept in the app's own folder in two
     * sizes. The same picture always gives the same address, `cover:` and a name.
     */
    suspend fun cover(file: FoundFile): Cover?

    /** Whether everything in [inner] is also in [outer]. False when the system cannot tell. */
    fun contains(outer: String, inner: String): Boolean
}

class FolderLost(cause: Throwable? = null) : Exception(cause)

/** Not [complete] when a part could not be read: then no file is declared missing. */
class Listing(val files: List<FoundFile>, val complete: Boolean)

data class FoundFile(
    val location: String,
    val name: String,
    val parent: String,
    val bytes: Long,
    val modifiedAtMs: Long,
)

data class Tags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val number: Int? = null,
    val disc: Int? = null,
    val year: Int? = null,
    val isrc: String? = null,
    val durationMs: Long? = null,
)

/**
 * Media3 or mpv. Every event carries the number of the load it speaks about, so late ones are
 * dropped.
 */
interface Sound {
    /** For one reader. None is lost, even when it is late. */
    val events: Flow<SoundEvent>

    /** Another app plays: ours does not start by itself. */
    val isTaken: Boolean
        get() = false

    fun load(load: Long, media: Media, startMs: Long, play: Boolean)

    /** Ready to follow without a gap. Null forgets it. */
    fun prepare(load: Long, media: Media?)

    /** Plays the prepared one now. One that is no longer there is [SoundEvent.Failed]. */
    fun skip(load: Long)

    fun play()

    fun pause()

    /** [seek] comes back in the events that follow it. */
    fun seek(seek: Long, positionMs: Long)

    fun stop()
}

/** With [http], the bytes are only read through it: it knows which addresses are allowed. */
class Media(
    val location: String,
    val headers: Map<String, String> = emptyMap(),
    val mime: String? = null,
    val http: Http? = null,
)

sealed interface SoundEvent {
    val load: Long

    /** Not [playing]: something paused it. Waiting for data is [Stalled]. */
    data class Moved(
        override val load: Long,
        val seek: Long,
        val positionMs: Long,
        val playing: Boolean,
    ) : SoundEvent

    data class Length(override val load: Long, val durationMs: Long) : SoundEvent

    data class Stalled(override val load: Long) : SoundEvent

    data class Ended(override val load: Long, val seek: Long) : SoundEvent

    /** [expired]: the address no longer works, ask for a new one. */
    data class Failed(override val load: Long, val problem: Problem, val expired: Boolean) :
        SoundEvent

    /** The prepared one is open and took over by itself. One that cannot be opened is [Failed]. */
    data class Started(override val load: Long) : SoundEvent
}

/** Where to play an item from, now. */
class Playable(
    val media: Media,
    val expiresAtMs: Long? = null,
    val talk: List<Talk> = emptyList(),
)

/** A part of a song that is not the song: talk or noise around it. */
data class Talk(val fromMs: Long, val toMs: Long)

/** Finds it: a download, a file, then the plugins. */
internal fun interface Opener {
    /** [fresh]: the last address stopped working, ask for another. */
    suspend fun open(item: Item, fresh: Boolean): Answer<Playable>
}
