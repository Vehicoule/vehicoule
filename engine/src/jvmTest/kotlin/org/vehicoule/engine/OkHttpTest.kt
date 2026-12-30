package org.vehicoule.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Buffer

class OkHttpTest {
    private val server = MockWebServer().apply { start() }
    private val toClose = mutableListOf<AutoCloseable>()

    private val localHttp = OkHttp(allowLoopback = true)

    @AfterTest
    fun tearDown() {
        localHttp.close()
        toClose.forEach(AutoCloseable::close)
        server.close()
    }

    private fun newServer(tls: TestTls? = null, h2: Boolean = false) =
        MockWebServer()
            .apply {
                if (h2) protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
                if (tls != null) useHttps(tls.serverContext.socketFactory)
                start()
            }
            .also(toClose::add)

    private fun ip(s: String): InetAddress = InetAddress.getByName(s)

    private fun local(
        resolve: (String) -> List<InetAddress> = { listOf(ip("127.0.0.1")) },
        hasNetwork: () -> Boolean = { true },
        customize: OkHttpClient.Builder.() -> Unit = {},
    ) = OkHttp(true, resolve, hasNetwork, customize).also(toClose::add)

    private fun strict(
        resolve: (String) -> List<InetAddress> = { listOf(ip("8.8.8.8")) },
        hasNetwork: () -> Boolean = { true },
    ) = OkHttp(false, resolve, hasNetwork).also(toClose::add)

    private fun response(
        code: Int = 200,
        body: String = "",
        vararg headers: Pair<String, String>,
        configure: MockResponse.Builder.() -> Unit = {},
    ) =
        MockResponse.Builder()
            .code(code)
            .apply {
                if (body.isNotEmpty()) body(body)
                for ((k, v) in headers) addHeader(k, v)
                configure()
            }
            .build()

    private suspend fun assertFailed(reason: HttpFailed.Reason, block: suspend () -> Unit) {
        assertEquals(reason, assertFailsWith<HttpFailed> { block() }.reason)
    }

    private fun CoroutineScope.serveRaw(
        wire: String,
        drainHeaders: Boolean = false,
    ): Pair<Int, Deferred<Unit>> {
        val sock = ServerSocket(0, 1, ip("127.0.0.1")).also(toClose::add)
        val task =
            async(Dispatchers.IO) {
                sock.accept().use { s ->
                    if (drainHeaders) {
                        val r = s.getInputStream().bufferedReader()
                        while (!r.readLine().isNullOrEmpty()) {}
                    }
                    s.getOutputStream().write(wire.toByteArray())
                }
            }
        return sock.localPort to task
    }

    private suspend fun CoroutineScope.assertCancelsFast(block: suspend () -> Unit) {
        val job = async(Dispatchers.IO) { block() }
        delay(80)
        val t0 = System.nanoTime()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 1_000)
    }

    @Test
    fun `no redirects, cookies, disk cache, or proxy auth`() = runBlocking {
        server.enqueue(response(302, "moved", "Location" to "/target"))
        server.enqueue(response(200, "final"))
        localHttp.send(Request(server.url("/start").toString())).use { reply ->
            assertEquals(302, reply.status)
            assertEquals("/target", reply.headers["location"])
            assertEquals("moved", reply.readAll().decodeToString())
        }
        assertEquals(1, server.requestCount)

        val s2 = newServer()
        s2.enqueue(
            response(200, "1", "Set-Cookie" to "s=1; Path=/", "Cache-Control" to "max-age=3600"),
        )
        s2.enqueue(response(200, "2"))
        val url = s2.url("/item").toString()
        localHttp.send(Request(url)).use { assertEquals("1", it.readAll().decodeToString()) }
        localHttp.send(Request(url)).use { assertEquals("2", it.readAll().decodeToString()) }
        assertEquals(2, s2.requestCount)
        s2.takeRequest()
        assertNull(s2.takeRequest().headers["Cookie"])

        val proxyServer = newServer()
        proxyServer.enqueue(response(407, "auth", "Proxy-Authenticate" to "Basic realm=\"corp\""))
        val proxied = local {
            proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyServer.hostName, proxyServer.port)))
        }
        proxied.send(Request("http://example.invalid/r")).use { reply ->
            assertEquals(407, reply.status)
            assertEquals("Basic realm=\"corp\"", reply.headers["proxy-authenticate"])
        }
        assertEquals(1, proxyServer.requestCount)
    }

    @Test
    fun `never retries 503 with Retry-After 0 or connection failures on POST`() = runBlocking {
        server.enqueue(response(503, "busy", "Retry-After" to "0"))
        server.enqueue(response(200, "second"))
        val post = Request(server.url("/p").toString(), "POST", body = "once".encodeToByteArray())
        localHttp.send(post).use { reply ->
            assertEquals(503, reply.status)
            assertEquals("0", reply.headers["retry-after"])
            assertEquals("busy", reply.readAll().decodeToString())
        }
        assertEquals(1, server.requestCount)

        val s2 = newServer()
        s2.enqueue(response(503, "busy", "Retry-After" to "0"))
        s2.enqueue(response(200, "ok"))
        localHttp.send(Request(s2.url("/g").toString())).use { reply ->
            assertEquals(503, reply.status)
            assertEquals("0", reply.headers["retry-after"])
        }
        assertEquals(1, s2.requestCount)

        val s3 = newServer()
        s3.enqueue(response { onResponseStart(SocketEffect.CloseSocket()) })
        s3.enqueue(response(200, "ok"))
        val req3 = Request(s3.url("/post").toString(), "POST", body = "once".encodeToByteArray())
        assertFailed(HttpFailed.Reason.FAILED) { localHttp.send(req3) }
        assertEquals(1, s3.requestCount)
    }

    @Test
    fun `refuses private, local, multicast, reserved, and embedded IPv4 addresses`() {
        val blocked =
            "127.0.0.1 127.255.255.254 10.0.0.1 172.16.0.1 172.31.255.255 192.168.1.1 " +
                "169.254.169.254 100.64.0.1 100.127.255.254 0.0.0.0 0.1.2.3 192.0.0.1 192.0.2.1 " +
                "192.88.99.1 198.18.0.1 198.19.255.254 198.51.100.1 203.0.113.1 224.0.0.1 " +
                "239.255.255.255 240.0.0.1 255.255.255.255 ::1 :: fc00::1 fd12:3456::1 fe80::1 " +
                "febf::1 ff02::1 ::ffff:127.0.0.1 ::ffff:10.0.0.1 ::127.0.0.1 ::10.0.0.1 " +
                "::8.8.8.8 64:ff9b::10.0.0.1 64:ff9b::127.0.0.1 64:ff9b:1::8.8.8.8 " +
                "2002:a00:1::1 2002:7f00:1::1 2001:0:4136:e378:8000:63bf:3fff:fdd2 2001:db8::1 " +
                "3fff::1"
        for (a in blocked.split(' ')) assertFalse(OkHttp.isAllowedAddress(ip(a)), "$a blocked")

        fun mapped(vararg b: Int) =
            InetAddress.getByAddress(ByteArray(10) + byteArrayOf(-1, -1) + b.map(Int::toByte))
        val scoped = Inet6Address.getByAddress("s", ip("2606:4700::1111").address, 1)
        assertFalse(OkHttp.isAllowedAddress(mapped(127, 0, 0, 1)))
        assertFalse(OkHttp.isAllowedAddress(mapped(10, 0, 0, 1)))
        assertFalse(OkHttp.isAllowedAddress(scoped))
        assertTrue(OkHttp.isAllowedAddress(mapped(8, 8, 8, 8)))

        assertTrue(OkHttp.isAllowedAddress(ip("127.0.0.1"), true))
        assertTrue(OkHttp.isAllowedAddress(ip("::1"), true))
        assertTrue(OkHttp.isAllowedAddress(mapped(127, 0, 0, 1), true))
        assertFalse(OkHttp.isAllowedAddress(ip("10.0.0.1"), true))
        assertFalse(OkHttp.isAllowedAddress(ip("64:ff9b::127.0.0.1"), true))

        val allowed =
            "8.8.8.8 1.1.1.1 172.15.255.255 172.32.0.1 100.63.255.255 100.128.0.1 " +
                "198.17.255.255 198.20.0.1 2606:4700::1111 64:ff9b::8.8.8.8 2002:808:808::1"
        for (a in allowed.split(' ')) assertTrue(OkHttp.isAllowedAddress(ip(a)), "$a allowed")
    }

    @Test
    fun `refuses mixed DNS answers, private IP literals, and non-https by default`() = runBlocking {
        val mixed = strict(resolve = { listOf(ip("8.8.8.8"), ip("10.0.0.1")) })
        assertFailed(HttpFailed.Reason.BLOCKED) { mixed.send(Request("https://mixed.example/")) }

        val lookups = AtomicInteger(0)
        val noDns = strict(resolve = { listOf(ip("8.8.8.8")).also { lookups.incrementAndGet() } })
        val bad =
            "https://127.0.0.1/ https://10.0.0.1/ https://[::1]/ https://127.1/ https://2130706433/ " +
                "http://example.org/ ftp://a/ bad"
        for (url in bad.split(' ')) assertFailed(HttpFailed.Reason.BLOCKED) {
            noDns.send(Request(url))
        }
        assertEquals(0, lookups.get())

        // Connection uses the checked DNS result without a second lookup.
        server.enqueue(response(200, "ok"))
        val checked =
            local(
                resolve = { host ->
                    lookups.incrementAndGet()
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                },
            )
        checked.send(Request("http://checked.example:${server.port}/ping")).use { reply ->
            assertEquals("ok", reply.readAll().decodeToString())
        }
        assertEquals(1, lookups.get())
    }

    @Test
    fun `timeout applies to DNS, headers, and then separately to each read`() = runBlocking {
        val slowDns = strict(resolve = { listOf(ip("8.8.8.8")).also { Thread.sleep(2_000) } })
        assertFailed(HttpFailed.Reason.TIMEOUT) {
            slowDns.send(Request("https://slow.example/", timeoutMs = 120))
        }

        server.enqueue(response(200, "late") { headersDelay(600, TimeUnit.MILLISECONDS) })
        assertFailed(HttpFailed.Reason.TIMEOUT) {
            localHttp.send(Request(server.url("/h").toString(), timeoutMs = 150))
        }

        val s2 = newServer()
        s2.enqueue(response(200, "0123456789") { bodyDelay(600, TimeUnit.MILLISECONDS) })
        localHttp.send(Request(s2.url("/b").toString(), timeoutMs = 150)).use { reply ->
            assertEquals(200, reply.status)
            assertFailed(HttpFailed.Reason.TIMEOUT) { reply.read() }
        }

        // Total transfer (~320 ms) exceeds timeoutMs (250 ms), while each read fits inside it.
        val s3 = newServer()
        s3.enqueue(response(200, "a".repeat(400)) { throttleBody(100, 80, TimeUnit.MILLISECONDS) })
        localHttp.send(Request(s3.url("/steady").toString(), timeoutMs = 250)).use { reply ->
            assertEquals(400, reply.readAll().size)
        }
    }

    @Test
    fun `classifies offline, unknown host, refused connection, and broken TLS`() = runBlocking {
        val offline = strict(resolve = { throw UnknownHostException("no") }, hasNetwork = { false })
        assertFailed(HttpFailed.Reason.OFFLINE) { offline.send(Request("https://x.example/")) }

        val online = strict(resolve = { throw UnknownHostException("nx") }, hasNetwork = { true })
        assertFailed(HttpFailed.Reason.FAILED) { online.send(Request("https://x.example/")) }

        var connected = true
        val route = local(hasNetwork = { connected }) { socketFactory(noRouteSocketFactory()) }
        assertFailed(HttpFailed.Reason.FAILED) { route.send(Request(server.url("/x").toString())) }
        connected = false
        assertFailed(HttpFailed.Reason.OFFLINE) { route.send(Request(server.url("/x").toString())) }
        val unusedPort = ServerSocket(0, 1, ip("127.0.0.1")).use { it.localPort }
        assertFailed(HttpFailed.Reason.FAILED) {
            localHttp.send(Request("http://127.0.0.1:$unusedPort/"))
        }

        val (plainPort, plainTask) = serveRaw("HTTP/1.1 200 OK\r\n\r\nnot tls")
        assertFailed(HttpFailed.Reason.FAILED) {
            localHttp.send(Request("https://127.0.0.1:$plainPort/plain"))
        }
        plainTask.await()

        val tlsServer = newServer(tls = createTestTls())
        tlsServer.enqueue(response(200, "secret"))
        assertFailed(HttpFailed.Reason.FAILED) {
            localHttp.send(Request("https://localhost:${tlsServer.port}/untrusted"))
        }
    }

    @Test
    fun `streams in pieces of at most 64 KB, rejects truncated bodies, and handles gzip`() =
        runBlocking {
            val payload = ByteArray(200_000) { (it % 251).toByte() }
            server.enqueue(response { body(Buffer().write(payload)) })
            localHttp.send(Request(server.url("/big").toString())).use { reply ->
                val out = ByteArrayOutputStream()
                var chunks = 0
                while (true) {
                    val part = reply.read() ?: break
                    assertTrue(part.isNotEmpty() && part.size <= 64 * 1024, "chunk ${part.size}")
                    out.write(part)
                    chunks++
                }
                assertTrue(chunks >= 4)
                assertContentEquals(payload, out.toByteArray())
                assertNull(reply.read())
            }

            val (cutPort, cutTask) =
                serveRaw("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort", drainHeaders = true)
            localHttp.send(Request("http://127.0.0.1:$cutPort/cut")).use { reply ->
                assertFailed(HttpFailed.Reason.FAILED) { reply.readAll() }
            }
            cutTask.await()

            server.enqueue(response { setHeader("Content-Length", "500") })
            localHttp.send(Request(server.url("/head").toString(), method = "HEAD")).use { reply ->
                assertEquals("500", reply.headers["content-length"])
                assertNull(reply.read())
            }

            val plain = "hello compressed world ".repeat(40).encodeToByteArray()
            val gz =
                ByteArrayOutputStream()
                    .apply { GZIPOutputStream(this).use { it.write(plain) } }
                    .toByteArray()
            repeat(2) {
                server.enqueue(
                    response(200, "", "Content-Encoding" to "gzip") { body(Buffer().write(gz)) },
                )
            }
            val gzUrl = server.url("/gz").toString()
            localHttp.send(Request(gzUrl)).use { reply ->
                assertContentEquals(plain, reply.readAll())
                assertNull(reply.headers["content-encoding"])
            }
            localHttp.send(Request(gzUrl, headers = mapOf("Accept-Encoding" to "gzip"))).use { reply
                ->
                assertContentEquals(gz, reply.readAll())
                assertEquals("gzip", reply.headers["content-encoding"])
            }
        }

    @Test
    fun `cancellation cancels at once and close is idempotent`() = runBlocking {
        val http = OkHttp(allowLoopback = true)

        server.enqueue(response { onResponseStart(SocketEffect.Stall) })
        assertCancelsFast { http.send(Request(server.url("/h").toString(), timeoutMs = 10_000)) }

        val s2 = newServer()
        s2.enqueue(response(200, "x".repeat(100)) { bodyDelay(10, TimeUnit.SECONDS) })
        val reply = http.send(Request(s2.url("/b").toString(), timeoutMs = 10_000))
        assertCancelsFast { reply.read() }

        reply.close()
        reply.close()
        http.close()
        http.close()
        assertFailed(HttpFailed.Reason.FAILED) { http.send(Request(server.url("/a").toString())) }
    }

    @Test
    fun `lowercases headers, joins repeats, and supports HTTP 2 over TLS`() = runBlocking {
        val tls = createTestTls()
        val tlsServer = newServer(tls = tls, h2 = true)
        tlsServer.enqueue(
            response(
                200,
                "h2-ok",
                "X-Custom" to "One",
                "x-custom" to "Two",
                "Content-Type" to "text/plain",
            ),
        )
        var negotiated: Protocol? = null
        val http = local {
            sslSocketFactory(tls.clientContext.socketFactory, tls.trustManager)
            addNetworkInterceptor { chain ->
                chain.proceed(chain.request()).also { negotiated = it.protocol }
            }
        }
        http.send(Request("https://localhost:${tlsServer.port}/h2")).use { reply ->
            assertEquals(200, reply.status)
            assertEquals("One, Two", reply.headers["x-custom"])
            assertEquals("text/plain", reply.headers["content-type"])
            assertEquals("h2-ok", reply.readAll().decodeToString())
        }
        assertEquals(Protocol.HTTP_2, negotiated)
    }

    private suspend fun Reply.readAll(): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) out.write(read() ?: break)
        return out.toByteArray()
    }

    private fun noRouteSocketFactory(): SocketFactory =
        object : SocketFactory() {
            private fun fail(): Nothing = throw NoRouteToHostException("no route")

            override fun createSocket(): Socket = fail()

            override fun createSocket(h: String, p: Int): Socket = fail()

            override fun createSocket(h: String, p: Int, lh: InetAddress, lp: Int): Socket = fail()

            override fun createSocket(h: InetAddress, p: Int): Socket = fail()

            override fun createSocket(a: InetAddress, p: Int, la: InetAddress, lp: Int): Socket =
                fail()
        }
}

private class TestTls(
    val serverContext: SSLContext,
    val clientContext: SSLContext,
    val trustManager: X509TrustManager,
)

/** Builds an in-memory self-signed localhost X.509 v3 certificate for HTTPS and HTTP/2 tests. */
private fun createTestTls(): TestTls {
    val kp =
        KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
    fun hex(s: String) =
        ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    fun tlv(tag: Int, b: ByteArray): ByteArray {
        val len =
            when {
                b.size < 128 -> byteArrayOf(b.size.toByte())
                b.size < 256 -> byteArrayOf(0x81.toByte(), b.size.toByte())
                else -> byteArrayOf(0x82.toByte(), (b.size ushr 8).toByte(), b.size.toByte())
            }
        return byteArrayOf(tag.toByte()) + len + b
    }
    fun seq(vararg parts: ByteArray) =
        tlv(0x30, ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray())

    val alg = seq(hex("06082a8648ce3d040302"))
    val cn = seq(tlv(0x31, seq(hex("0603550403"), tlv(0x0c, "localhost".toByteArray()))))
    val dates =
        seq(tlv(0x17, "250101000000Z".toByteArray()), tlv(0x17, "350101000000Z".toByteArray()))
    val san = seq(tlv(0x82, "localhost".toByteArray()), tlv(0x87, byteArrayOf(127, 0, 0, 1)))
    val ext = tlv(0xa3, seq(seq(hex("0603551d11"), tlv(0x04, san))))
    val v3 = tlv(0xa0, tlv(0x02, byteArrayOf(2)))
    val tbs = seq(v3, tlv(0x02, byteArrayOf(1)), alg, cn, dates, cn, kp.public.encoded, ext)
    val sig =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(tbs)
            sign()
        }
    val der = seq(tbs, alg, tlv(0x03, byteArrayOf(0) + sig))
    val cert =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der))
            as X509Certificate
    val ks =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, charArrayOf())
            setKeyEntry("s", kp.private, charArrayOf(), arrayOf(cert))
        }
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(ks, charArrayOf())
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(ks)
    val tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    return TestTls(
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) },
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) },
        tm,
    )
}
