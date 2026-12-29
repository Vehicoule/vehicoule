package org.vehicoule.engine

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer

class OkHttpRoutesTest {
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
}
