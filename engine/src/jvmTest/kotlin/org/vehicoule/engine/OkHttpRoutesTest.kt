package org.vehicoule.engine

import java.net.InetAddress
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer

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

    /** Two servers on one port: "4" on IPv4 and "6" on IPv6. Only "old.example" has no IPv6. */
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
                    if (host == "old.example") listOf(v4) else listOf(v6, v4)
                }
                OkHttp(allowLoopback = true, resolve, hasNetwork = { true }).use { http ->
                    block(four) { host ->
                        val reply = http.send(Request("http://$host:${four.port}/"))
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
}
