package org.vehicoule.android

import android.content.Intent
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.vehicoule.app.Incoming

/** Hard cap for untrusted intents (links and `.vehicoule` files) sent by another app. */
internal const val MAX_INCOMING_BYTES = 2 * 1024 * 1024

internal const val SHARED_CACHE_DIR = "shared"

internal sealed interface IntentTarget {
    data class Link(val url: String) : IntentTarget

    data class FileUri(val uri: Uri?) : IntentTarget

    data class Rejected(val reason: String) : IntentTarget

    data object Ignored : IntentTarget
}

internal sealed interface LimitedRead {
    class Ok(val bytes: ByteArray) : LimitedRead

    data object TooLarge : LimitedRead
}

/** Fast check on the main thread before dispatching hostile intent I/O to a worker thread. */
internal fun isIncomingViewIntent(action: String?, flags: Int): Boolean =
    action == Intent.ACTION_VIEW && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

internal fun classifyIntent(
    action: String?,
    flags: Int,
    scheme: String?,
    host: String?,
    rawUri: String?,
    uri: Uri? = null,
    maxBytes: Int = MAX_INCOMING_BYTES,
): IntentTarget {
    if (!isIncomingViewIntent(action, flags)) return IntentTarget.Ignored
    if (rawUri.isNullOrBlank()) return IntentTarget.Ignored
    return when {
        scheme.equals("vehicoule", ignoreCase = true) ->
            when {
                !host.equals("open", ignoreCase = true) -> IntentTarget.Ignored
                rawUri.toByteArray(Charsets.UTF_8).size > maxBytes ->
                    IntentTarget.Rejected("Link exceeds 2 MB limit")
                else -> IntentTarget.Link(rawUri)
            }
        scheme.equals("content", ignoreCase = true) || scheme.equals("file", ignoreCase = true) ->
            IntentTarget.FileUri(uri)
        else -> IntentTarget.Ignored
    }
}

/** Reads at most [maxBytes] from an untrusted stream without buffering excess bytes. */
internal fun readLimited(stream: InputStream, maxBytes: Int = MAX_INCOMING_BYTES): LimitedRead {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val want = minOf(buffer.size, maxBytes - total + 1)
        val count = stream.read(buffer, 0, want)
        if (count < 0) return LimitedRead.Ok(out.toByteArray())
        if (total + count > maxBytes) return LimitedRead.TooLarge
        out.write(buffer, 0, count)
        total += count
    }
}

/** Reads a hostile incoming intent off the main thread, returning null for unrelated intents. */
internal fun readIncoming(intent: Intent?, open: (Uri) -> InputStream?): Incoming? {
    val data = intent?.data
    return when (
        val target =
            classifyIntent(
                action = intent?.action,
                flags = intent?.flags ?: 0,
                scheme = data?.scheme,
                host = data?.host,
                rawUri = data?.toString(),
                uri = data,
            )
    ) {
        IntentTarget.Ignored -> null
        is IntentTarget.Rejected -> Incoming.Failed(target.reason)
        is IntentTarget.Link -> Incoming.Link(target.url)
        is IntentTarget.FileUri -> {
            val uri = target.uri ?: return Incoming.Failed("Could not open file")
            readFileUri(uri, open)
        }
    }
}

internal fun readFileUri(
    uri: Uri,
    open: (Uri) -> InputStream?,
    maxBytes: Int = MAX_INCOMING_BYTES,
): Incoming {
    val result =
        try {
            val stream = open(uri) ?: return Incoming.Failed("Could not open file")
            stream.use { readLimited(it, maxBytes) }
        } catch (_: IOException) {
            return Incoming.Failed("Could not read file")
        } catch (_: SecurityException) {
            return Incoming.Failed("Could not access file")
        } catch (_: IllegalArgumentException) {
            return Incoming.Failed("Invalid file address")
        }
    return when (result) {
        is LimitedRead.Ok -> Incoming.File(result.bytes)
        LimitedRead.TooLarge -> Incoming.Failed("File exceeds 2 MB limit")
    }
}

internal fun safeShareFileName(raw: String): String {
    val leaf = raw.substringAfterLast('/').substringAfterLast('\\')
    val clean =
        leaf
            .filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == ' ' }
            .trim()
            .trimStart('.')
    val base = clean.ifEmpty { "shared" }.take(80).trimEnd()
    return if (base.endsWith(".vehicoule", ignoreCase = true)) base else "$base.vehicoule"
}

/** Writes a shared `.vehicoule` file inside the single cache subfolder exposed by FileProvider. */
internal fun writeSharedFile(cacheDir: File, name: String, bytes: ByteArray): File {
    val dir = File(cacheDir, SHARED_CACHE_DIR)
    if (!dir.exists()) check(dir.mkdirs() || dir.isDirectory) { "Could not create $dir" }
    val target = File(dir, safeShareFileName(name))
    require(target.canonicalFile.parentFile == dir.canonicalFile) { "Invalid share target" }
    val temp = File.createTempFile("share-", ".tmp", dir)
    try {
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.writeBytes(bytes)
        }
    } finally {
        if (temp.exists()) temp.delete()
    }
    return target
}
