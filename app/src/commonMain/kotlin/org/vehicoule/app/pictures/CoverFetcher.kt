package org.vehicoule.app.pictures

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Buffer
import okio.FileSystem
import okio.IOException
import org.vehicoule.api.Answer

/**
 * Gives the image loader what the engine has at an [address]. What comes from the network is kept
 * on [disk], where the next start of the app finds it.
 */
internal class CoverFetcher(
    private val address: String,
    private val read: suspend (String) -> Answer<ByteArray>,
    /** Null for what is a file of the device already. */
    private val disk: DiskCache?,
    private val files: FileSystem,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        disk
            ?.orNull { openSnapshot(address) }
            ?.let {
                val kept = ImageSource(it.data, disk.fileSystem, address, it)
                return SourceFetchResult(kept, null, DataSource.DISK)
            }
        val bytes =
            when (val answer = read(address)) {
                is Answer.Ok -> answer.value
                is Answer.Failed -> throw IOException("No cover: ${answer.problem}")
            }
        if (tooLarge(bytes)) throw IOException("Cover too large")
        disk?.keep(bytes)
        return SourceFetchResult(
            ImageSource(Buffer().write(bytes), files),
            null,
            DataSource.NETWORK,
        )
    }

    /** Both write the list of files first when it is missing, which a full disk refuses. */
    private fun <T> DiskCache.orNull(open: DiskCache.() -> T?): T? =
        try {
            open()
        } catch (_: IOException) {
            null
        }

    private fun DiskCache.keep(bytes: ByteArray) {
        val editor = orNull { openEditor(address) } ?: return
        var kept = false
        try {
            fileSystem.write(editor.data) { write(bytes) }
            editor.commit()
            kept = true
        } catch (_: IOException) {
            // A full disk: it is shown all the same.
        } finally {
            // Left open, nothing could be kept at this address any more. It may fail as well.
            if (!kept)
                try {
                    editor.abort()
                } catch (_: IOException) {}
        }
    }

    class Factory(private val read: suspend (String) -> Answer<ByteArray>) :
        Fetcher.Factory<Address> {
        override fun create(data: Address, options: Options, imageLoader: ImageLoader) =
            CoverFetcher(
                data.value,
                read,
                if (data.online) imageLoader.diskCache else null,
                options.fileSystem,
            )
    }
}

/** From its first bytes: decoding it would take hundreds of megabytes. */
internal expect fun tooLarge(bytes: ByteArray): Boolean

internal const val MAX_PIXELS = 40_000_000L
