package org.vehicoule.desktop

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.min

private const val MAX_FLAC_PICTURE_BASE64_CHARS = ((MAX_COVER_BYTES + 65_536) / 3) * 4 + 1_048_576
private const val MAX_FLAC_HEADER_FIELD = 65_536
private const val OGG_MAGIC_LE = 0x5367674F // "OggS" in little-endian
private const val OGG_TAIL_WINDOW_BYTES = 65_536L

/** Reads the final Ogg granule position from the file tail to avoid scanning whole Opus streams. */
internal fun readLastOggGranulePosition(file: File, expectedSerial: Int): Long? = runCatching {
    RandomAccessFile(file, "r").use { raf ->
        val len = raf.length()
        if (len < 27L) return null
        val windowSize = min(len, OGG_TAIL_WINDOW_BYTES).toInt()
        val buf = ByteArray(windowSize)
        raf.seek(len - windowSize)
        raf.readFully(buf)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        for (i in (windowSize - 27) downTo 0) {
            if (bb.getInt(i) != OGG_MAGIC_LE || buf[i + 4] != 0.toByte()) continue
            val tableEnd = i + 27 + (buf[i + 26].toInt() and 0xFF)
            if (tableEnd > windowSize) continue
            var payloadLen = 0
            for (s in (i + 27) until tableEnd) payloadLen += buf[s].toInt() and 0xFF
            if (tableEnd + payloadLen <= windowSize && bb.getInt(i + 14) == expectedSerial) {
                val granule = bb.getLong(i + 6)
                if (granule >= 0L) return granule
            }
        }
        null
    }
}
    .getOrNull()

/** Validates header lengths of a base64 FLAC picture block before allocating the image bytes. */
internal fun decodeFlacPictureBlockBase64(base64: String): ByteArray? {
    if (base64.isEmpty() || base64.length > MAX_FLAC_PICTURE_BASE64_CHARS) return null
    val ascii =
        object : InputStream() {
            var pos = 0

            override fun read(): Int =
                if (pos >= base64.length) -1
                else base64[pos++].code.let { if (it <= 0x7F) it else '?'.code }
        }
    return runCatching {
        Base64.getMimeDecoder().wrap(ascii).use { decoded ->
            val data = DataInputStream(decoded)
            data.readInt() // picture type
            val mimeLen = data.readInt()
            if (mimeLen !in 0..MAX_FLAC_HEADER_FIELD) return null
            data.skipNBytes(mimeLen.toLong())
            val descLen = data.readInt()
            if (descLen !in 0..MAX_FLAC_HEADER_FIELD) return null
            data.skipNBytes(descLen.toLong())
            repeat(4) { data.readInt() } // width, height, color depth, indexed colors
            val dataLen = data.readInt()
            if (dataLen !in 1..MAX_COVER_BYTES) return null
            ByteArray(dataLen).also { data.readFully(it) }
        }
    }
        .getOrNull()
}
