package org.vehicoule.engine

import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request as OkRequest
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource

/**
 * JVM and Android [Http] adapter backed by one OkHttp client: no redirects, cookies, disk cache or
 * proxy, one retry only (see [ask]), and private or local addresses are refused after DNS.
 */
class OkHttp
internal constructor(
    private val allowLoopback: Boolean,
    private val resolve: (String) -> List<InetAddress>,
    private val hasNetwork: () -> Boolean,
    customize: OkHttpClient.Builder.() -> Unit = {},
) : Http, AutoCloseable {
    constructor(
        allowLoopback: Boolean = false,
        hasNetwork: () -> Boolean = ::machineHasNetwork,
    ) : this(allowLoopback, Dns.SYSTEM::lookup, hasNetwork)

    private val closed = AtomicBoolean(false)

    /**
     * IPv4 or IPv6, whichever answered first. Many servers tie a media address to the IP that asked
     * for it, so the next host must see us with the same one.
     */
    private val family = AtomicReference<Class<out InetAddress>?>(null)

    private val client: OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
            // Five by default. Each plugin and the downloads have their own limits.
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = maxRequests })
            .eventListener(Opened)
            .connectionSpecs(
                if (allowLoopback) listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT)
                else listOf(ConnectionSpec.MODERN_TLS),
            )
            .followRedirects(false)
            // A proxy would resolve the names itself, out of reach of our check.
            .proxy(Proxy.NO_PROXY)
            .retryOnConnectionFailure(false)
            .dns(CheckedDns(oneFamily = true))
            .addInterceptor(::applyTimeouts)
            .addNetworkInterceptor(::singleExchange)
            .apply(customize)
            .build()

    /** For a host that [family] does not reach. The others keep asking with [client] meanwhile. */
    private val anyFamily = client.newBuilder().dns(CheckedDns(oneFamily = false)).build()

    override suspend fun send(request: Request): Reply {
        if (closed.get()) throw HttpFailed(HttpFailed.Reason.FAILED)
        if (request.timeoutMs <= 0L) throw HttpFailed(HttpFailed.Reason.TIMEOUT)

        val url = request.url.toHttpUrlOrNull() ?: throw HttpFailed(HttpFailed.Reason.BLOCKED)
        if (url.scheme != "https" && !(allowLoopback && url.scheme == "http")) {
            throw HttpFailed(HttpFailed.Reason.BLOCKED)
        }
        // OkHttp skips Dns.lookup for IP literals, so check them before dialing.
        val literal = parseIpLiteral(url.host)
        val shortened = literal == null && url.host.all { it.isDigit() || it == '.' } // "127.1"
        if (shortened || literal != null && !isAllowedAddress(literal, allowLoopback)) {
            throw HttpFailed(HttpFailed.Reason.BLOCKED)
        }

        val state = CallState(request.timeoutMs)
        val okRequest =
            try {
                val method = request.method.uppercase()
                val body = request.body ?: if (method in METHODS_WITH_BODY) ByteArray(0) else null
                OkRequest.Builder()
                    .url(url)
                    .method(method, body?.let(::oneShotBody))
                    .tag(CallState::class.java, state)
                    .apply {
                        for ((name, value) in request.headers) addHeader(name, value)
                    }
                    .build()
            } catch (e: IllegalArgumentException) {
                throw HttpFailed(HttpFailed.Reason.FAILED, e)
            }

        var received: Response? = null
        try {
            withTimeoutOrNull(request.timeoutMs) {
                try {
                    val kept = family.get()
                    try {
                        received = ask(client, okRequest, state)
                    } catch (e: IOException) {
                        coroutineContext.ensureActive()
                        // Nothing was sent: the network may have changed, so try every address.
                        if (kept == null || state.exchanges.get() > 0) throw e
                        state.anyFamily = true
                        received = ask(anyFamily, okRequest, state)
                    }
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    throw classify(e)
                }
            } ?: throw HttpFailed(HttpFailed.Reason.TIMEOUT)
        } catch (e: Throwable) {
            // It may have come at the very moment the time was up.
            received?.close()
            throw e
        }
        val response = checkNotNull(received)

        return OkHttpReply(
            call = state.call,
            response = response,
            headers = responseHeaders(response.headers, state.savedRetryAfter),
            timeoutMs = request.timeoutMs,
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    /** Before a GET, OkHttp does not look whether the server closed the connection it kept. */
    private suspend fun ask(client: OkHttpClient, request: OkRequest, state: CallState): Response =
        try {
            awaitResponse(state.start(client.newCall(request)))
        } catch (e: IOException) {
            val wasCut = state.exchanges.get() > 0 && e !is InterruptedIOException
            if (request.method != "GET" || !state.isKept || !wasCut) throw e
            // The other kept ones may be closed too.
            client.connectionPool.evictAll()
            awaitResponse(state.start(client.newCall(request)))
        }

    private suspend fun awaitResponse(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    cont.resume(response) { _, value, _ -> value.close() }
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            },
        )
    }

    private fun applyTimeouts(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val state = request.tag(CallState::class.java) ?: return chain.proceed(request)
        val clamped = state.timeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val isFree = state.anyFamily || family.get() == null
        val connect = if (isFree) clamped else minOf(clamped, KEPT_CONNECT_MS)
        return chain
            .withConnectTimeout(connect, TimeUnit.MILLISECONDS)
            .withWriteTimeout(clamped, TimeUnit.MILLISECONDS)
            .withReadTimeout(clamped, TimeUnit.MILLISECONDS)
            .proceed(request)
    }

    /**
     * Prevents OkHttp from ever sending a second network request for one call, including its
     * automatic retry on 503 with `Retry-After: 0`.
     */
    private fun singleExchange(chain: Interceptor.Chain): Response {
        val state = chain.request().tag(CallState::class.java)
        if (state != null && state.exchanges.incrementAndGet() > 1) {
            throw IOException("automatic retry refused")
        }
        val connection = chain.connection()
        // OkHttp notices the end of an HTTP/2 connection by itself.
        if (connection?.protocol() == Protocol.HTTP_2) state?.isKept = false
        connection?.route()?.socketAddress?.address?.javaClass?.let { found ->
            if (state?.anyFamily != true) family.compareAndSet(null, found)
            // The kept connections would still show the old address.
            else if (family.getAndSet(found) != found) client.connectionPool.evictAll()
        }
        val response = chain.proceed(chain.request())
        if (response.code == 503) {
            val retryAfter = response.headers("Retry-After")
            if (retryAfter.isNotEmpty()) {
                state?.savedRetryAfter = retryAfter
                return response.newBuilder().removeHeader("Retry-After").build()
            }
        }
        return response
    }

    private inner class CheckedDns(private val oneFamily: Boolean) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = resolve(hostname)
            if (addresses.isEmpty()) throw UnknownHostException(hostname)
            if (addresses.any { !isAllowedAddress(it, allowLoopback) }) {
                throw BlockedAddressException(hostname)
            }
            val kept = family.get().takeIf { oneFamily } ?: return addresses
            return addresses.filter(kept::isInstance).ifEmpty { addresses }
        }
    }

    private fun classify(error: Throwable): HttpFailed {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 16) {
            when (cur) {
                is BlockedAddressException -> return HttpFailed(HttpFailed.Reason.BLOCKED, error)
                is SocketTimeoutException,
                is InterruptedIOException -> return HttpFailed(HttpFailed.Reason.TIMEOUT, error)
                is NoRouteToHostException,
                is UnknownHostException -> return routeFailure(error)
                is SocketException -> if (cur.isUnreachable()) return routeFailure(error)
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
            depth++
        }
        return HttpFailed(HttpFailed.Reason.FAILED, error)
    }

    private fun routeFailure(error: Throwable) =
        HttpFailed(if (hasNetwork()) HttpFailed.Reason.FAILED else HttpFailed.Reason.OFFLINE, error)

    private inner class OkHttpReply(
        private val call: Call,
        private val response: Response,
        override val headers: Map<String, String>,
        private val timeoutMs: Long,
    ) : Reply {
        override val status: Int = response.code

        private val source: BufferedSource = response.body.source()
        private val expectedLength: Long =
            if (promisesBody(response)) response.body.contentLength() else -1L
        private val closed = AtomicBoolean(false)
        private var bytesRead = 0L
        private var finished = false

        override suspend fun read(): ByteArray? =
            withContext(Dispatchers.IO) {
                coroutineContext.ensureActive()
                if (finished) return@withContext null
                if (closed.get()) throw HttpFailed(HttpFailed.Reason.FAILED)
                val done = AtomicBoolean(false)
                // invokeOnCompletion waits for blocking I/O to finish; a child suspended on
                // invokeOnCancellation runs synchronously when the calling coroutine cancels.
                val cancelWatcher =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        suspendCancellableCoroutine<Nothing> { cont ->
                            cont.invokeOnCancellation { if (!done.get()) call.cancel() }
                        }
                    }
                val timeout = source.timeout()
                timeout.timeout(timeoutMs, TimeUnit.MILLISECONDS)
                timeout.deadlineNanoTime(
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs),
                )
                try {
                    val chunk = Buffer()
                    val count = source.read(chunk, CHUNK_SIZE.toLong())
                    coroutineContext.ensureActive()
                    if (count == -1L) {
                        finished = true
                        timeout.clearDeadline()
                        close()
                        if (expectedLength >= 0L && bytesRead < expectedLength) {
                            throw HttpFailed(HttpFailed.Reason.FAILED)
                        }
                        return@withContext null
                    }
                    bytesRead += count
                    chunk.readByteArray()
                } catch (e: CancellationException) {
                    close()
                    throw e
                } catch (e: HttpFailed) {
                    timeout.clearDeadline()
                    close()
                    throw e
                } catch (e: IOException) {
                    timeout.clearDeadline()
                    close()
                    coroutineContext.ensureActive()
                    throw classify(e)
                } finally {
                    done.set(true)
                    cancelWatcher.cancel()
                    timeout.clearDeadline()
                }
            }

        override fun close() {
            if (closed.compareAndSet(false, true)) response.close()
        }
    }

    private class CallState(val timeoutMs: Long) {
        val exchanges = AtomicInteger(0)
        @Volatile var savedRetryAfter: List<String> = emptyList()
        @Volatile var anyFamily = false
        /** Its connection was there before it. */
        @Volatile var isKept = true
        lateinit var call: Call

        fun start(call: Call) = call.also {
            this.call = it
            exchanges.set(0)
            isKept = true
        }
    }

    private object Opened : EventListener() {
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            call.request().tag(CallState::class.java)?.isKept = false
        }
    }

    private class BlockedAddressException(host: String) : UnknownHostException(host)

    internal companion object {
        private const val CHUNK_SIZE = 64 * 1024
        private const val KEPT_CONNECT_MS = 3_000
        private val METHODS_WITH_BODY =
            setOf("POST", "PUT", "PATCH", "PROPPATCH", "QUERY", "REPORT")

        private fun oneShotBody(bytes: ByteArray): RequestBody =
            object : RequestBody() {
                override fun contentType(): MediaType? = null

                override fun contentLength(): Long = bytes.size.toLong()

                override fun isOneShot(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    sink.write(bytes)
                }
            }

        private fun promisesBody(response: Response): Boolean {
            if (response.request.method == "HEAD") return false
            val code = response.code
            return code !in 100..199 && code != 204 && code != 304
        }

        private fun responseHeaders(
            headers: Headers,
            savedRetryAfter: List<String>,
        ): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (i in 0 until headers.size) {
                val name = headers.name(i).lowercase()
                val value = headers.value(i)
                out[name] = out[name]?.let { "$it, $value" } ?: value
            }
            if (savedRetryAfter.isNotEmpty() && "retry-after" !in out) {
                out["retry-after"] = savedRetryAfter.joinToString(", ")
            }
            return out
        }

        private fun SocketException.isUnreachable(): Boolean {
            val msg = message?.lowercase() ?: return false
            return "unreachable" in msg || "no route" in msg
        }

        private fun parseIpLiteral(host: String): InetAddress? {
            if (':' !in host && !isIpv4Literal(host)) return null
            return runCatching { InetAddress.getByName(host) }.getOrNull()
        }

        private fun isIpv4Literal(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                part.isNotEmpty() && part.all(Char::isDigit) && (part.toIntOrNull() in 0..255)
            }
        }

        /**
         * True only for globally routable unicast addresses (plus loopback when [allowLoopback]).
         * Refuses loopback, RFC 1918, link-local, CGNAT, 0/8, 192.0.0/24, 198.18/15, multicast,
         * reserved, documentation, IPv6 ULA/link-local/multicast/scoped, and IPv4 embedded in IPv6
         * (mapped, compatible, NAT64 64:ff9b::/96, 6to4 2002::/16, Teredo 2001::/32).
         */
        internal fun isAllowedAddress(
            address: InetAddress,
            allowLoopback: Boolean = false,
        ): Boolean {
            if (
                address is Inet6Address && (address.scopeId != 0 || address.scopedInterface != null)
            ) {
                return false
            }
            val a = address.address
            if (a.size == 4) return isAllowedV4(a, 0, allowLoopback)
            if (a.size != 16) return false
            if (allZero(a, 0, 15) && a[15] == 1.toByte()) return allowLoopback // ::1
            val w0 = word(a, 0)
            val w1 = word(a, 2)
            if (allZero(a, 0, 10) && word(a, 10) == 0xffff) {
                return isAllowedV4(a, 12, allowLoopback) // ::ffff:a.b.c.d
            }
            if (w0 == 0x0064 && w1 == 0xff9b && allZero(a, 4, 12)) {
                return isAllowedV4(a, 12, allowLoopback = false) // 64:ff9b::/96 NAT64
            }
            if ((a[0].toInt() and 0xe0) != 0x20) return false // only 2000::/3 is global unicast
            if (w0 == 0x2001 && w1 < 0x0200) return false // 2001::/23 incl. Teredo 2001::/32
            if (w0 == 0x2001 && w1 == 0x0db8) return false // documentation
            if (w0 == 0x3fff && (w1 and 0xf000) == 0) return false // documentation
            if (w0 == 0x2002) return isAllowedV4(a, 2, allowLoopback = false) // 6to4
            return true
        }

        private fun isAllowedV4(a: ByteArray, offset: Int, allowLoopback: Boolean): Boolean {
            val b0 = a[offset].toInt() and 0xff
            val b1 = a[offset + 1].toInt() and 0xff
            val b2 = a[offset + 2].toInt() and 0xff
            if (b0 == 127) return allowLoopback
            if (b0 == 0 || b0 == 10 || b0 >= 224) return false
            if (b0 == 100 && b1 in 64..127) return false
            if (b0 == 169 && b1 == 254) return false
            if (b0 == 172 && b1 in 16..31) return false
            if (b0 == 192 && b1 == 168) return false
            if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) return false
            if (b0 == 192 && b1 == 88 && b2 == 99) return false
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false
            if (b0 == 198 && b1 == 51 && b2 == 100) return false
            if (b0 == 203 && b1 == 0 && b2 == 113) return false
            return true
        }

        private fun word(a: ByteArray, i: Int): Int =
            ((a[i].toInt() and 0xff) shl 8) or (a[i + 1].toInt() and 0xff)

        private fun allZero(a: ByteArray, from: Int, to: Int): Boolean =
            (from until to).all { a[it].toInt() == 0 }

        /** True when at least one non-loopback interface is up with a non-link-local address. */
        internal fun machineHasNetwork(): Boolean = runCatching {
            NetworkInterface.getNetworkInterfaces()?.asSequence()?.any { iface ->
                runCatching {
                        iface.isUp &&
                            !iface.isLoopback &&
                            iface.inetAddresses.asSequence().any {
                                !it.isLoopbackAddress && !it.isLinkLocalAddress
                            }
                    }
                    .getOrDefault(false)
            } ?: true
        }
            .getOrDefault(true)
    }
}
