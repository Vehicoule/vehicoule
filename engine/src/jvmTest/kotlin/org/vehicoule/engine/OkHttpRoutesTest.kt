package org.vehicoule.engine

import java.net.InetAddress
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect

class OkHttpRoutesTest {
    @Test
    fun `unreachable socket errors are offline only without a network`() = runBlocking {
        for (connected in listOf(false, true)) {
            val expected = if (connected) HttpFailed.Reason.FAILED else HttpFailed.Reason.OFFLINE
            OkHttp(true, { throw SocketException("Network unreachable") }, { connected }).use {
                val failure =
                    assertFailsWith<HttpFailed> { it.send(Request("https://up.example/")) }
                assertEquals(expected, failure.reason)
            }
        }
    }

    @Test
    fun `an address that does not answer gives way to the next one`() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse(body = "hello"))
            // Nothing listens on ::1, as with a broken IPv6 connection.
            val addresses = listOf("::1", "127.0.0.1").map(InetAddress::getByName)
            OkHttp(allowLoopback = true, resolve = { addresses }, hasNetwork = { true }).use { http
                ->
                val reply = http.send(Request("http://both.example:${server.port}/"))
                assertEquals("hello", reply.read()?.decodeToString())
                reply.close()
            }
        }
    }

    /**
     * Two servers on one port: "4" on IPv4 and "6" on IPv6. "old.example" has no IPv6 and
     * "down.example" nothing at all.
     */
    private fun onBoth(
        block: suspend (four: MockWebServer, ask: suspend (String) -> String) -> Unit,
    ) = runBlocking {
        val (v4, v6) = listOf("127.0.0.1", "::1").map(InetAddress::getByName)
        MockWebServer().use { four ->
            MockWebServer().use { six ->
                four.start(v4, 0)
                six.start(v6, four.port)
                repeat(4) {
                    four.enqueue(MockResponse(body = "4"))
                    six.enqueue(MockResponse(body = "6"))
                }
                val resolve = { host: String ->
                    when (host) {
                        "old.example" -> listOf(v4)
                        "down.example" -> throw UnknownHostException(host)
                        else -> listOf(v6, v4)
                    }
                }
                OkHttp(allowLoopback = true, resolve, hasNetwork = { true }).use { http ->
                    block(four) { host ->
                        val port = if (':' in host) "" else ":${four.port}"
                        val reply = http.send(Request("http://$host$port/"))
                        reply.read()!!.decodeToString().also { reply.close() }
                    }
                }
            }
        }
    }

    @Test
    fun `every host sees the same address of ours`() = onBoth { _, ask ->
        assertEquals("4", ask("old.example"))
        assertEquals("4", ask("one.example"))
        assertEquals("4", ask("two.example"))
    }

    @Test
    fun `when that address stops working the other one takes over, for good`() =
        onBoth { four, ask ->
            assertEquals("4", ask("old.example"))
            four.close()
            assertEquals("6", ask("one.example"))
            assertEquals("6", ask("two.example"))
        }

    @Test
    fun `one host that is down does not change the address the others see`() = onBoth { _, ask ->
        assertEquals("4", ask("old.example"))
        assertFailsWith<HttpFailed> { ask("down.example") }
        assertEquals("4", ask("one.example"))
    }

    @Test
    fun `when the address changes, the kept connections of the old one are left`() =
        onBoth { _, ask ->
            assertEquals("4", ask("old.example"))
            assertEquals("4", ask("one.example"))
            MockWebServer().use { onlySix ->
                onlySix.start(InetAddress.getByName("::1"), 0)
                onlySix.enqueue(MockResponse(body = "only 6"))
                assertEquals("only 6", ask("two.example:${onlySix.port}"))
            }
            assertEquals("6", ask("one.example"))
        }

    private suspend fun OkHttp.body(url: String) =
        send(Request(url)).use { it.read()?.decodeToString() }

    @Test
    fun `a GET is asked again when the server had closed its kept connections`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/").toString()
            val once =
                MockResponse.Builder()
                    .body("1")
                    .headersDelay(200, TimeUnit.MILLISECONDS)
                    .onResponseEnd(SocketEffect.CloseSocket())
                    .build()
            repeat(2) { server.enqueue(once) }
            OkHttp(allowLoopback = true).use { http ->
                val both = List(2) { async { http.body(url) } }
                assertEquals(listOf<String?>("1", "1"), both.awaitAll())
                delay(200)
                server.enqueue(MockResponse(body = "2"))
                assertEquals("2", http.body(url))
                assertEquals(3, server.requestCount)
            }
        }
    }

    @Test
    fun `a GET cut on a new connection is not asked again`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(),
            )
            server.enqueue(MockResponse(body = "again"))
            OkHttp(allowLoopback = true).use { http ->
                assertFailsWith<HttpFailed> { http.body(server.url("/").toString()) }
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `eight requests to one host go together`() = runBlocking {
        MockWebServer().use { server ->
            val together = CountDownLatch(8)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        together.countDown()
                        return MockResponse(body = "${together.await(3, TimeUnit.SECONDS)}")
                    }
                }
            server.start()
            OkHttp(allowLoopback = true).use { http ->
                val all = List(8) { async { http.body(server.url("/").toString()) } }
                assertEquals(List<String?>(8) { "true" }, all.awaitAll())
            }
        }
    }
}
