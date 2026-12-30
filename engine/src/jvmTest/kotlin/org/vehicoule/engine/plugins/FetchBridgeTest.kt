package org.vehicoule.engine.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FetchBridgeTest {
    private val fake = FakeHttp {
        if (it.url.endsWith("/start")) FakeReply.text("", 307, mapOf("Location" to "/end"))
        else FakeReply.text("")
    }
    private val bridge = FetchBridge(GuardedHttp(fake, listOf("up.example")), 5_000)

    @Test
    fun `redirects share the request limit across fetches`() = runBlocking {
        val request = """{"url":"https://up.example/start"}"""
        repeat(32) { assertTrue(bridge.handle(request).contains("\"ok\":true")) }
        assertTrue(bridge.handle(request).contains("blocked"))
        assertEquals(64, fake.requests.size)
    }

    @Test
    fun `each redirected upload spends the body bytes again`() = runBlocking {
        val body = "a".repeat(3_000_000)
        val request = """{"url":"https://up.example/start","method":"POST","body":"$body"}"""
        repeat(2) { assertTrue(bridge.handle(request).contains("\"ok\":true")) }
        assertTrue(bridge.handle(request).contains("blocked"))
        assertEquals(5, fake.requests.size)
    }

    @Test
    fun `uploads spend their UTF-8 bytes before sending`() = runBlocking {
        val body = "界".repeat(1_000_000)
        val request = """{"url":"https://up.example/end","method":"POST","body":"$body"}"""
        repeat(5) { assertTrue(bridge.handle(request).contains("\"ok\":true")) }
        assertTrue(bridge.handle(request).contains("blocked"))
        assertEquals(5, fake.requests.size)
    }

    @Test
    fun `a redirect to GET spends no additional upload bytes`() = runBlocking {
        fake.routeText("https://up.example/post", "", 303, mapOf("Location" to "/end"))
        val body = "a".repeat(3_000_000)
        val request = """{"url":"https://up.example/post","method":"POST","body":"$body"}"""
        repeat(5) { assertTrue(bridge.handle(request).contains("\"ok\":true")) }
        assertEquals(10, fake.requests.size)
    }
}
