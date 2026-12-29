package org.vehicoule.android

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class LocalFileTest {
    private val bytes = ByteArray(200_000) { (it * 7).toByte() }

    private class Disk(private val bytes: ByteArray) : DataSource {
        var reads = 0
        private var at = 0

        override fun open(dataSpec: DataSpec) = bytes.size.toLong()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            reads++
            if (at == bytes.size) return -1
            val count = minOf(length, bytes.size - at)
            bytes.copyInto(buffer, offset, at, at + count)
            return count.also { at += it }
        }

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun getUri(): Uri? = null

        override fun close() = Unit
    }

    @Test
    fun `reads of ten bytes do not each go to the disk`() {
        val disk = Disk(bytes)
        val file = BufferedLocal(disk)
        val out = ByteArray(bytes.size)
        var done = 0
        while (true) {
            // Small ones, and now and then a big one.
            val wanted = if (done % 70_000 < 10) 50_000 else 10
            val count = file.read(out, done, minOf(wanted, out.size - done).coerceAtLeast(1))
            if (count < 0 || done + count == out.size) break
            done += count
        }
        assertContentEquals(bytes, out)
        assertTrue(disk.reads < 20, "${disk.reads} reads")
    }
}
