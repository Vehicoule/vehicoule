package org.vehicoule.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import org.vehicoule.engine.backup.BackupSnapshot
import org.vehicoule.engine.sharing.exchangeJson

internal actual fun decompose(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD)

internal actual fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun deflateRaw(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
    try {
        DeflaterOutputStream(out, deflater).use { it.write(bytes) }
    } finally {
        deflater.end()
    }
    return out.toByteArray()
}

internal actual fun inflateRaw(bytes: ByteArray, maxBytes: Int): ByteArray? {
    if (bytes.isEmpty() || maxBytes < 0) return null
    val inflater = Inflater(true)
    try {
        inflater.setInput(bytes)
        val chunks = ArrayList<ByteArray>()
        var total = 0
        val scratch = ByteArray(16 * 1024)
        while (!inflater.finished()) {
            val count = inflater.inflate(scratch)
            if (count > 0) {
                if (count > maxBytes - total) return null
                chunks += scratch.copyOf(count)
                total += count
            } else if (inflater.needsInput() || inflater.needsDictionary()) {
                return null
            }
        }
        if (inflater.remaining != 0) return null
        return joinChunks(chunks, total)
    } catch (_: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal actual fun gzip(snapshot: BackupSnapshot): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { exchangeJson.encodeToStream(snapshot, it) }
    return out.toByteArray()
}

// Count even whitespace, without keeping the inflated bytes or a second copy as a String.
@OptIn(ExperimentalSerializationApi::class)
internal actual fun gunzip(bytes: ByteArray, maxBytes: Int): BackupSnapshot? {
    if (bytes.size < 18) return null
    val stream =
        object : GZIPInputStream(ByteArrayInputStream(bytes)) {
            private var left = maxBytes
            private val bounds = JsonBounds()
            // decodeFromStream replaces malformed UTF-8. Never silently change an ID.
            private val utf8 = Charsets.UTF_8.newDecoder()
            private val pending = ByteBuffer.allocate(8192)
            private val chars = CharBuffer.allocate(pending.capacity())

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val n = super.read(buffer, offset, minOf(length, left + 1, pending.remaining()))
                require(n <= left)
                if (n > 0) {
                    left -= n
                    bounds.feed(buffer, offset, n)
                    pending.put(buffer, offset, n)
                }
                pending.flip()
                chars.clear()
                require(utf8.decode(pending, chars, n < 0).isUnderflow)
                pending.compact()
                return n
            }
        }
    return try {
        stream.use { exchangeJson.decodeFromStream<BackupSnapshot>(it) }
    } catch (_: OutOfMemoryError) {
        // Within the limits, and still too much for this device: refused, rather than closed.
        null
    }
}

private fun joinChunks(chunks: List<ByteArray>, total: Int): ByteArray {
    val out = ByteArray(total)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(out, offset)
        offset += chunk.size
    }
    return out
}
