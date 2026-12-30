package org.vehicoule.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater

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

internal actual fun gzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}

internal actual fun gunzip(bytes: ByteArray, maxBytes: Int): ByteArray? {
    if (bytes.size < 18 || maxBytes < 0) return null
    if (bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return null
    val chunks = ArrayList<ByteArray>()
    var total = 0
    val scratch = ByteArray(64 * 1024)
    return try {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            while (true) {
                val count = input.read(scratch)
                if (count < 0) break
                if (count > maxBytes - total) return null
                chunks += scratch.copyOf(count)
                total += count
            }
        }
        joinChunks(chunks, total)
    } catch (_: IOException) {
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
