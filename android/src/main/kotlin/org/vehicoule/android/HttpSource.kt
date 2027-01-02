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
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.vehicoule.api.Problem
import org.vehicoule.engine.Http
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Media

internal const val INTERNAL_SCHEME = "vehicoule"
private const val INTERNAL_PREFIX = "$INTERNAL_SCHEME://load/"
internal const val UNSET = C.LENGTH_UNSET.toLong()
private val RANGE_RX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
private val UNSATISFIABLE_RX = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

internal data class ContentRange(val start: Long, val end: Long, val total: Long?)

internal sealed interface RangePlan {
    data class Ok(val skipBytes: Long, val responseRemaining: Long, val resourceRemaining: Long) :
        RangePlan

    data object Empty : RangePlan

    data class HttpError(val status: Int) : RangePlan

    data object OutOfRange : RangePlan

    data class InvalidRange(val detail: String) : RangePlan
}

private val SCHEME_RX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")

internal fun internalMediaUri(load: Long): String = "$INTERNAL_PREFIX$load"

internal fun parseInternalLoadId(uri: String): Long? =
    uri.removePrefix(INTERNAL_PREFIX).takeIf { it != uri }?.toLongOrNull()

internal fun isAllowedRemoteScheme(scheme: String?): Boolean =
    scheme.equals("http", true) || scheme.equals("https", true)

internal fun uriSchemeOf(location: String): String? = SCHEME_RX.find(location)?.groupValues?.get(1)

/** Always sends a byte `Range` (even from 0) and `Accept-Encoding: identity`. */
internal fun buildRangeHeaders(
    mediaHeaders: Map<String, String>,
    position: Long,
    length: Long,
): Map<String, String> =
    buildMap(mediaHeaders.size + 2) {
        for ((k, v) in mediaHeaders) {
            if (!k.equals("range", true) && !k.equals("accept-encoding", true)) put(k, v)
        }
        val end = if (length != UNSET && length > 0L) "${position + length - 1L}" else ""
        put("Range", "bytes=$position-$end")
        put("Accept-Encoding", "identity")
    }

internal fun parseContentRange(header: String): ContentRange? {
    val g = RANGE_RX.matchEntire(header.trim())?.groupValues ?: return null
    val start = g[1].toLongOrNull() ?: return null
    val end = g[2].toLongOrNull() ?: return null
    val total = if (g[3] == "*") null else g[3].toLongOrNull() ?: return null
    return if (end == Long.MAX_VALUE || end < start || (total != null && end >= total)) null
    else ContentRange(start, end, total)
}

internal fun parseUnsatisfiableTotal(header: String): Long? =
    UNSATISFIABLE_RX.matchEntire(header.trim())?.groupValues?.get(1)?.toLongOrNull()

internal fun limited(length: Long, available: Long): Long =
    when {
        length == UNSET -> available
        available == UNSET -> length
        else -> minOf(length, available)
    }

internal fun planRangeResponse(
    status: Int,
    headers: Map<String, String>,
    requestedStart: Long,
    requestedLength: Long,
): RangePlan {
    if (requestedStart < 0L) return RangePlan.OutOfRange
    if (requestedLength == 0L) return RangePlan.Empty
    val lower = headers.entries.associate { it.key.lowercase() to it.value }
    val len = lower["content-length"]?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
    return when (status) {
        206 -> {
            val raw = lower["content-range"] ?: return RangePlan.InvalidRange("Missing range")
            val cr = parseContentRange(raw) ?: return RangePlan.InvalidRange("Bad range: $raw")
            if (cr.start != requestedStart) return RangePlan.InvalidRange("Bad start: ${cr.start}")
            val span = cr.end - cr.start + 1L
            if (len != null && len != span) return RangePlan.InvalidRange("Bad length: $len")
            val available = cr.total?.minus(requestedStart) ?: UNSET
            RangePlan.Ok(0L, span, limited(requestedLength, available))
        }
        200 -> {
            if (len != null && requestedStart > len) return RangePlan.OutOfRange
            if (requestedStart == len) return RangePlan.Empty
            val rem = limited(requestedLength, len?.minus(requestedStart) ?: UNSET)
            RangePlan.Ok(requestedStart, rem, rem)
        }
        416 -> {
            val total = lower["content-range"]?.let(::parseUnsatisfiableTotal)
            if (total != null && requestedStart == total) RangePlan.Empty else RangePlan.OutOfRange
        }
        else -> RangePlan.HttpError(status)
    }
}

internal fun mapHttpStatusError(status: Int): FailureInfo =
    when (status) {
        401,
        403,
        410 -> FailureInfo(Problem.UNAVAILABLE, expired = true)
        429 -> FailureInfo(Problem.TOO_MANY_REQUESTS)
        404 -> FailureInfo(Problem.NOT_FOUND)
        else -> FailureInfo(Problem.UNAVAILABLE)
    }

internal class HttpFailedIoException(val failed: HttpFailed) :
    IOException(failed.reason.name, failed)

internal class DisallowedSchemeException(val scheme: String?) :
    IOException("Disallowed scheme: $scheme")

internal class InvalidRangeException(detail: String) : IOException(detail)

internal class HttpStatusIoException(
    val status: Int,
    val responseHeaders: Map<String, List<String>>,
) : IOException("HTTP $status")

/** Tracks active [Media] entries for loads using [Media.http] and cancels readers on removal. */
internal class MediaRegistry {
    private class Entry(val media: Media) {
        val readers: MutableSet<HttpRangeReader> = Collections.newSetFromMap(ConcurrentHashMap())
    }

    private val entries = ConcurrentHashMap<Long, Entry>()
    val isEmpty
        get() = entries.isEmpty()

    fun register(load: Long, media: Media) = cancel(entries.put(load, Entry(media)))

    fun lookup(load: Long): Media? = entries[load]?.media

    fun attach(load: Long, reader: HttpRangeReader): Boolean {
        val entry = entries[load] ?: return false
        entry.readers.add(reader)
        if (entries[load] === entry) return true
        entry.readers.remove(reader)
        reader.close()
        return false
    }

    fun detach(load: Long, reader: HttpRangeReader) {
        entries[load]?.readers?.remove(reader)
    }

    fun unregister(load: Long) = cancel(entries.remove(load))

    fun clear() = entries.keys.toList().forEach(::unregister)

    private fun cancel(entry: Entry?) {
        entry ?: return
        entry.readers.toList().forEach(HttpRangeReader::close)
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

    private val reader =
        HttpRangeReader(http, media.location, media.headers) {
            check(Looper.myLooper() != Looper.getMainLooper()) { "HttpSource ran on main thread" }
        }
    private var spec: DataSpec? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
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

    override fun getResponseHeaders(): Map<String, List<String>> = reader.responseHeaders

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
        } catch (e: HttpStatusIoException) {
            val h = e.responseHeaders
            throw InvalidResponseCodeException(e.status, null, e, h, spec, ByteArray(0))
        } catch (e: HttpFailedIoException) {
            val code =
                when (e.failed.reason) {
                    HttpFailed.Reason.OFFLINE -> Pe.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    HttpFailed.Reason.TIMEOUT -> Pe.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                    HttpFailed.Reason.BLOCKED -> Pe.ERROR_CODE_IO_NO_PERMISSION
                    HttpFailed.Reason.FAILED -> Pe.ERROR_CODE_IO_UNSPECIFIED
                }
            throw HttpDataSourceException(e.message ?: "HTTP failed", e, spec, code, type)
        } catch (e: DataSourceException) {
            throw e
        } catch (e: IOException) {
            throw HttpDataSourceException.createForIOException(e, spec, type)
        }
}
