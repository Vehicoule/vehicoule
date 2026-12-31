package org.vehicoule.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import org.vehicoule.engine.backup.BackupSnapshot
import org.vehicoule.engine.sharing.exchangeJson
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.posix.memset
import platform.zlib.MAX_WBITS
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_BEST_COMPRESSION
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun decompose(text: String): String =
    (text as NSString).decomposedStringWithCompatibilityMapping

@OptIn(ExperimentalForeignApi::class)
internal actual fun sha256(bytes: ByteArray): ByteArray {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    // An empty array has no first element to point at.
    CC_SHA256(if (bytes.isEmpty()) null else bytes.refTo(0), bytes.size.toUInt(), digest.refTo(0))
    return digest.toByteArray()
}

internal actual fun deflateRaw(bytes: ByteArray): ByteArray =
    zlibCompress(bytes, level = Z_BEST_COMPRESSION, windowBits = -MAX_WBITS)

internal actual fun inflateRaw(bytes: ByteArray, maxBytes: Int): ByteArray? =
    zlibDecompress(bytes, maxBytes, windowBits = -MAX_WBITS)

internal actual fun gzip(snapshot: BackupSnapshot): ByteArray =
    zlibCompress(
        exchangeJson.encodeToString(snapshot).encodeToByteArray(),
        level = Z_DEFAULT_COMPRESSION,
        windowBits = MAX_WBITS + 16,
    )

internal actual fun gunzip(bytes: ByteArray, maxBytes: Int): BackupSnapshot? {
    if (bytes.size < 18 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return null
    val depth = JsonDepth()
    val raw =
        zlibDecompress(bytes, maxBytes, windowBits = MAX_WBITS + 16) { chunk, size ->
            depth.feed(chunk, 0, size)
        } ?: return null
    return exchangeJson.decodeFromString(raw.decodeToString(throwOnInvalidSequence = true))
}

@OptIn(ExperimentalForeignApi::class)
private fun zlibCompress(bytes: ByteArray, level: Int, windowBits: Int): ByteArray = memScoped {
    val strm = alloc<z_stream>()
    memset(strm.ptr, 0, sizeOf<z_stream>().convert())
    val init =
        deflateInit2_(
            strm.ptr,
            level,
            Z_DEFLATED,
            windowBits,
            8,
            Z_DEFAULT_STRATEGY,
            ZLIB_VERSION,
            sizeOf<z_stream>().toInt(),
        )
    check(init == Z_OK) { "zlib deflateInit2 failed: $init" }
    val chunks = ArrayList<ByteArray>()
    var total = 0
    val outBuf = UByteArray(16 * 1024)
    val input = bytes.asUByteArray()
    try {
        input.usePinned { inPin ->
            outBuf.usePinned { outPin ->
                strm.next_in = if (bytes.isEmpty()) null else inPin.addressOf(0)
                strm.avail_in = bytes.size.toUInt()
                while (true) {
                    strm.next_out = outPin.addressOf(0)
                    strm.avail_out = outBuf.size.toUInt()
                    val status = deflate(strm.ptr, Z_FINISH)
                    val produced = outBuf.size - strm.avail_out.toInt()
                    if (produced > 0) {
                        chunks += outBuf.asByteArray().copyOf(produced)
                        total += produced
                    }
                    if (status == Z_STREAM_END) break
                    check(status == Z_OK) { "zlib deflate failed: $status" }
                }
            }
        }
    } finally {
        if (deflateEnd(strm.ptr) != Z_OK) Unit
    }
    joinChunks(chunks, total)
}

@OptIn(ExperimentalForeignApi::class)
private fun zlibDecompress(
    bytes: ByteArray,
    maxBytes: Int,
    windowBits: Int,
    onChunk: ((ByteArray, Int) -> Unit)? = null,
): ByteArray? =
    memScoped {
        if (bytes.isEmpty() || maxBytes < 0) return null
        val strm = alloc<z_stream>()
        memset(strm.ptr, 0, sizeOf<z_stream>().convert())
        val init = inflateInit2_(strm.ptr, windowBits, ZLIB_VERSION, sizeOf<z_stream>().toInt())
        if (init != Z_OK) return null
        val chunks = ArrayList<ByteArray>()
        var total = 0
        val outBuf = UByteArray(16 * 1024)
        val input = bytes.asUByteArray()
        try {
            input.usePinned { inPin ->
                outBuf.usePinned { outPin ->
                    strm.next_in = inPin.addressOf(0)
                    strm.avail_in = bytes.size.toUInt()
                    while (true) {
                        strm.next_out = outPin.addressOf(0)
                        strm.avail_out = outBuf.size.toUInt()
                        val status = inflate(strm.ptr, Z_NO_FLUSH)
                        val produced = outBuf.size - strm.avail_out.toInt()
                        if (produced > 0) {
                            if (produced > maxBytes - total) return null
                            val chunk = outBuf.asByteArray().copyOf(produced)
                            onChunk?.invoke(chunk, produced)
                            chunks += chunk
                            total += produced
                        }
                        when (status) {
                            Z_STREAM_END ->
                                return if (strm.avail_in == 0u) joinChunks(chunks, total) else null
                            Z_OK -> if (produced == 0 && strm.avail_in == 0u) return null
                            else -> return null
                        }
                    }
                }
            }
        } finally {
            if (inflateEnd(strm.ptr) != Z_OK) Unit
        }
        null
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
