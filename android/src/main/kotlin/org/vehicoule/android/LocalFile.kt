package org.vehicoule.android

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource

private const val LOCAL_BUFFER = 32 * 1024

@OptIn(UnstableApi::class)
internal inline fun localSource(scheme: String?, content: () -> DataSource): DataSource? =
    when (scheme) {
        "file" -> FileDataSource()
        "content" -> content()
        else -> null
    }

/**
 * Media3 looks for the format of a file by reading ten bytes at a time, thousands of times.
 * Straight from the system, that alone took 100 ms on the phone.
 */
@OptIn(UnstableApi::class)
internal class BufferedLocal(private val file: DataSource) : DataSource by file {
    private val ahead = ByteArray(LOCAL_BUFFER)
    private var from = 0
    private var until = 0

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (from == until) {
            if (length >= ahead.size) return file.read(buffer, offset, length)
            val count = file.read(ahead, 0, ahead.size)
            if (count <= 0) return count
            from = 0
            until = count
        }
        val count = minOf(length, until - from)
        ahead.copyInto(buffer, offset, from, from + count)
        from += count
        return count
    }
}
