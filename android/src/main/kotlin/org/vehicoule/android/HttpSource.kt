package org.vehicoule.android

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException as Pe
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.vehicoule.engine.Http
import org.vehicoule.engine.Media
import org.vehicoule.engine.PastEndException
import org.vehicoule.engine.RangeReader

internal const val INTERNAL_SCHEME = "vehicoule"
private const val INTERNAL_PREFIX = "$INTERNAL_SCHEME://load/"
private val SCHEME_RX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")

internal fun internalMediaUri(load: Long): String = "$INTERNAL_PREFIX$load"

internal fun parseInternalLoadId(uri: String): Long? =
    uri.removePrefix(INTERNAL_PREFIX).takeIf { it != uri }?.toLongOrNull()

internal fun isAllowedRemoteScheme(scheme: String?): Boolean =
    scheme.equals("http", true) || scheme.equals("https", true)

internal fun uriSchemeOf(location: String): String? = SCHEME_RX.find(location)?.groupValues?.get(1)

internal class DisallowedSchemeException(val scheme: String?) :
    IOException("Disallowed scheme: $scheme")

/** Tracks active [Media] entries for loads using [Media.http] and cancels readers on removal. */
internal class MediaRegistry {
    private class Entry(val media: Media) {
        val readers: MutableSet<RangeReader> = Collections.newSetFromMap(ConcurrentHashMap())
    }

    private val entries = ConcurrentHashMap<Long, Entry>()
    val isEmpty
        get() = entries.isEmpty()

    fun register(load: Long, media: Media) = cancel(entries.put(load, Entry(media)))

    fun lookup(load: Long): Media? = entries[load]?.media

    fun attach(load: Long, reader: RangeReader): Boolean {
        val entry = entries[load] ?: return false
        entry.readers.add(reader)
        if (entries[load] === entry) return true
        entry.readers.remove(reader)
        reader.close()
        return false
    }

    fun detach(load: Long, reader: RangeReader) {
        entries[load]?.readers?.remove(reader)
    }

    fun unregister(load: Long) = cancel(entries.remove(load))

    fun clear() = entries.keys.toList().forEach(::unregister)

    private fun cancel(entry: Entry?) {
        entry ?: return
        entry.readers.toList().forEach(RangeReader::close)
        entry.readers.clear()
    }
}

/** Routes `http(s)` strictly through [Media.http], allowing only `file:` and `content:` locally. */
@OptIn(UnstableApi::class)
class HttpSource
internal constructor(private val context: Context, private val registry: MediaRegistry) :
    DataSource {

    internal class Factory(private val context: Context, private val registry: MediaRegistry) :
        DataSource.Factory {
        override fun createDataSource(): DataSource =
            HttpSource(context.applicationContext, registry)
    }

    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme?.lowercase()
        val chosen: DataSource =
            when (scheme) {
                INTERNAL_SCHEME -> {
                    val load =
                        parseInternalLoadId(dataSpec.uri.toString())
                            ?: throw openDenied(dataSpec, scheme)
                    val media = registry.lookup(load) ?: throw openDenied(dataSpec, scheme)
                    val http = media.http ?: throw openDenied(dataSpec, scheme)
                    val remote = uriSchemeOf(media.location)
                    if (!isAllowedRemoteScheme(remote)) throw openDenied(dataSpec, remote)
                    HttpRangeDataSource(load, media, http, registry)
                }
                else ->
                    localSource(scheme) { ContentDataSource(context) }?.let(::BufferedLocal)
                        ?: throw openDenied(dataSpec, scheme)
            }
        listeners.forEach(chosen::addTransferListener)
        delegate = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        delegate?.close()
        delegate = null
    }

    private fun openDenied(spec: DataSpec, scheme: String?) =
        HttpDataSourceException(
            "Disallowed scheme: $scheme",
            DisallowedSchemeException(scheme),
            spec,
            Pe.ERROR_CODE_IO_NO_PERMISSION,
            HttpDataSourceException.TYPE_OPEN,
        )
}

@OptIn(UnstableApi::class)
private class HttpRangeDataSource(
    private val load: Long,
    media: Media,
    http: Http,
    private val registry: MediaRegistry,
) : BaseDataSource(/* isNetwork= */ true) {

    private val reader = RangeReader(http, media.location, media.headers)
    private var spec: DataSpec? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        check(Looper.myLooper() != Looper.getMainLooper()) { "HttpSource ran on main thread" }
        return mapIo(dataSpec, HttpDataSourceException.TYPE_OPEN) {
            if (!registry.attach(load, reader)) throw InterruptedIOException("Load cancelled")
            reader.open(dataSpec.position, dataSpec.length).also {
                opened = true
                transferStarted(dataSpec)
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = spec ?: return C.RESULT_END_OF_INPUT
        return mapIo(active, HttpDataSourceException.TYPE_READ) {
            reader.read(buffer, offset, length).also { if (it > 0) bytesTransferred(it) }
        }
    }

    override fun getUri(): Uri? = spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        reader.responseHeaders.mapValues { listOf(it.value) }

    override fun close() {
        registry.detach(load, reader)
        reader.close()
        spec = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private inline fun <T> mapIo(spec: DataSpec, type: Int, block: () -> T): T =
        try {
            block()
        } catch (e: PastEndException) {
            throw DataSourceException(e, Pe.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        } catch (e: IOException) {
            throw HttpDataSourceException.createForIOException(e, spec, type)
        }
}
