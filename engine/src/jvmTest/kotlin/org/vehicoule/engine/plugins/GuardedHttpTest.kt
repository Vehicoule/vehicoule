package org.vehicoule.engine.plugins

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.Request

class GuardedHttpTest {
    @Test
    fun `allows https on listed hosts regardless of case, trailing dot, or port 443`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example", "*.beta.example"))
        val allowed =
            listOf(
                "https://api.alpha.example/path?a=1",
                "https://API.ALPHA.EXAMPLE/path",
                "https://api.alpha.example./path",
                "https://api.alpha.example:443/path",
                "https://sub.beta.example/x",
                "https://a.b.beta.example/x",
                "https://SUB.BETA.EXAMPLE.:443/x",
            )
        for (url in allowed) {
            fake.clearRecorded()
            val reply = http.send(Request(url))
            assertEquals(200, reply.status, url)
            assertEquals("ok", reply.read()?.decodeToString(), url)
            reply.close()
            assertEquals(1, fake.requests.size, url)
        }
    }

    @Test
    fun `wildcard host covers subdomains only and not the apex or lookalikes`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example", "*.beta.example"))
        val denied =
            listOf(
                "https://beta.example/",
                "https://notbeta.example/",
                "https://beta.example.evil.example/",
                "https://sub.api.alpha.example/",
                "https://other.example/",
            )
        for (url in denied) {
            val e = assertFailsWith<HttpFailed>(url) { http.send(Request(url)) }
            assertEquals(HttpFailed.Reason.BLOCKED, e.reason, url)
        }
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `refuses non-https schemes, non-443 ports, and userinfo without calling http`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        val denied =
            listOf(
                "http://api.alpha.example/",
                "ftp://api.alpha.example/",
                "file:///etc/hosts",
                "https://api.alpha.example:8443/",
                "https://api.alpha.example:80/",
                "https://user@api.alpha.example/",
                "https://user:pass@api.alpha.example/",
                "https://api.alpha.example@other.example/",
                "https://other.example@api.alpha.example/",
            )
        for (url in denied) {
            val e = assertFailsWith<HttpFailed>(url) { http.send(Request(url)) }
            assertEquals(HttpFailed.Reason.BLOCKED, e.reason, url)
        }
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `refuses IP addresses, localhost, dot-local, and single-label hosts even when listed`() =
        runTest {
            val fake = FakeHttp { FakeReply.text("ok") }
            val http =
                GuardedHttp(
                    fake,
                    listOf(
                        "127.0.0.1",
                        "8.8.8.8",
                        "[::1]",
                        "::1",
                        "2130706433",
                        "0x7f.1",
                        "0x7f.0.0.1",
                        "0177.0.0.1",
                        "localhost",
                        "*.localhost",
                        "box.local",
                        "*.local",
                        "intranet",
                        "*.intranet",
                    ),
                )
            val denied =
                listOf(
                    "https://127.0.0.1/",
                    "https://8.8.8.8/",
                    "https://[::1]/",
                    "https://[2606:4700::1111]/",
                    "https://2130706433/",
                    "https://0x7f.1/",
                    "https://0x7f.0.0.1/",
                    "https://0177.0.0.1/",
                    "https://localhost/",
                    "https://sub.localhost/",
                    "https://box.local/",
                    "https://a.b.local/",
                    "https://intranet/",
                )
            for (url in denied) {
                val e = assertFailsWith<HttpFailed>(url) { http.send(Request(url)) }
                assertEquals(HttpFailed.Reason.BLOCKED, e.reason, url)
            }
            assertTrue(fake.requests.isEmpty())
        }

    @Test
    fun `refuses spaces, control characters, backslashes, and non-ASCII hosts`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example", "*.alpha.example"))
        val denied =
            listOf(
                "",
                "https:/api.alpha.example/",
                "https:///api.alpha.example/",
                "https://api.alpha.example/a b",
                "https://api.alpha.example/a\nb",
                "https://api.alpha.example/a\rb",
                "https://api.alpha.example/a\tb",
                "https://api.alpha.example/\u0000",
                "https://api.alpha.example\\@other.example/",
                "https://api.alpha.example/a\\b",
                "https://exämple.alpha.example/",
                "https://api.alpha.example%2eother.example/",
            )
        for (url in denied) {
            val e = assertFailsWith<HttpFailed>(url) { http.send(Request(url)) }
            assertEquals(HttpFailed.Reason.BLOCKED, e.reason, url)
        }
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `follows up to five redirects, resolves relative locations, and closes intermediate replies`() =
        runTest {
            val fake = FakeHttp()
            fake.routeText(
                "https://api.alpha.example/start",
                "",
                301,
                mapOf("Location" to "/a//s1"),
            )
            fake.routeText("https://api.alpha.example/a//s1", "", 302, mapOf("Location" to "s2"))
            fake.routeText(
                "https://api.alpha.example/a//s2",
                "",
                303,
                mapOf("Location" to "https://cdn.alpha.example/dir/s3"),
            )
            fake.routeText(
                "https://cdn.alpha.example/dir/s3",
                "",
                307,
                mapOf("Location" to "../s4"),
            )
            fake.routeText(
                "https://cdn.alpha.example/s4",
                "",
                308,
                mapOf("Location" to "/done?ok=1"),
            )
            fake.routeText("https://cdn.alpha.example/done?ok=1", "arrived", 200)

            val http = GuardedHttp(fake, listOf("*.alpha.example"))
            val reply = http.send(Request("https://api.alpha.example/start"))
            assertEquals(200, reply.status)
            assertEquals("arrived", reply.read()?.decodeToString())
            assertEquals(6, fake.requests.size)
            // The five redirect replies must already be closed; the final reply is ours to close.
            assertTrue(fake.replies.take(5).all { it.closed })
            assertTrue(!fake.replies.last().closed)
            reply.close()
        }

    @Test
    fun `refuses a sixth redirect and closes its reply`() = runTest {
        val fake = FakeHttp()
        for (i in 0..5) {
            fake.routeText(
                "https://api.alpha.example/hop/$i",
                "",
                302,
                mapOf("Location" to "/hop/${i + 1}"),
            )
        }
        fake.routeText("https://api.alpha.example/hop/6", "too far", 200)

        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        val e =
            assertFailsWith<HttpFailed> { http.send(Request("https://api.alpha.example/hop/0")) }
        assertTrue(
            e.reason == HttpFailed.Reason.BLOCKED || e.reason == HttpFailed.Reason.FAILED,
            "unexpected reason: ${e.reason}",
        )
        assertTrue(fake.requests.none { it.url.endsWith("/hop/6") })
        assertTrue(fake.replies.all { it.closed })
    }

    @Test
    fun `blocks a redirect to a disallowed host or non-https address and closes its reply`() =
        runTest {
            val badTargets =
                listOf(
                    "https://other.example/steal",
                    "http://api.alpha.example/downgrade",
                    "https://127.0.0.1/local",
                    "https://api.alpha.example/a\\b",
                )
            for (target in badTargets) {
                val fake = FakeHttp()
                fake.routeText(
                    "https://api.alpha.example/go",
                    "",
                    302,
                    mapOf("Location" to target),
                )
                val http = GuardedHttp(fake, listOf("api.alpha.example"))
                val e =
                    assertFailsWith<HttpFailed>(target) {
                        http.send(Request("https://api.alpha.example/go"))
                    }
                assertEquals(HttpFailed.Reason.BLOCKED, e.reason, target)
                assertEquals(1, fake.requests.size, target)
                assertTrue(fake.replies.single().closed, target)
            }
        }

    @Test
    fun `turns 303 and 301 or 302 after POST into GET without body while keeping POST on 307 and 308`() =
        runTest {
            val payload = "hello".encodeToByteArray()
            for (status in listOf(301, 302, 303)) {
                val fake = FakeHttp()
                fake.routeText(
                    "https://api.alpha.example/post",
                    "",
                    status,
                    mapOf("Location" to "/next"),
                )
                fake.routeText("https://api.alpha.example/next", "ok", 200)
                val http = GuardedHttp(fake, listOf("api.alpha.example"))
                http
                    .send(
                        Request("https://api.alpha.example/post", method = "POST", body = payload),
                    )
                    .close()
                val second = fake.requests[1]
                assertEquals("GET", second.method, "status $status")
                assertNull(second.body, "status $status")
            }

            for (status in listOf(307, 308)) {
                val fake = FakeHttp()
                fake.routeText(
                    "https://api.alpha.example/post",
                    "",
                    status,
                    mapOf("Location" to "/next"),
                )
                fake.routeText("https://api.alpha.example/next", "ok", 200)
                val http = GuardedHttp(fake, listOf("api.alpha.example"))
                http
                    .send(
                        Request("https://api.alpha.example/post", method = "POST", body = payload),
                    )
                    .close()
                val second = fake.requests[1]
                assertEquals("POST", second.method, "status $status")
                assertContentEquals(payload, second.body, "status $status")
            }
        }

    @Test
    fun `drops authorization and cookie headers when redirecting to another host`() = runTest {
        val fake = FakeHttp()
        fake.routeText(
            "https://api.alpha.example/start",
            "",
            302,
            mapOf("Location" to "https://cdn.alpha.example/end"),
        )
        fake.routeText("https://cdn.alpha.example/end", "ok", 200)
        val http = GuardedHttp(fake, listOf("*.alpha.example"))
        http
            .send(
                Request(
                    "https://api.alpha.example/start",
                    headers =
                        mapOf(
                            "Authorization" to "Bearer secret",
                            "Cookie" to "sid=123",
                            "Accept" to "application/json",
                        ),
                ),
            )
            .close()
        val first = fake.requests[0]
        val second = fake.requests[1]
        assertEquals("Bearer secret", first.headerIgnoreCase("authorization"))
        assertEquals("sid=123", first.headerIgnoreCase("cookie"))
        assertNull(second.headerIgnoreCase("authorization"))
        assertNull(second.headerIgnoreCase("cookie"))
        assertEquals("application/json", second.headerIgnoreCase("accept"))
    }

    @Test
    fun `keeps authorization and cookie headers when redirecting on the same host`() = runTest {
        val fake = FakeHttp()
        fake.routeText(
            "https://api.alpha.example/start",
            "",
            302,
            mapOf("Location" to "/end"),
        )
        fake.routeText("https://api.alpha.example/end", "ok", 200)
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        http
            .send(
                Request(
                    "https://api.alpha.example/start",
                    headers = mapOf("Authorization" to "Bearer secret", "Cookie" to "sid=123"),
                ),
            )
            .close()
        val second = fake.requests[1]
        assertEquals("Bearer secret", second.headerIgnoreCase("authorization"))
        assertEquals("sid=123", second.headerIgnoreCase("cookie"))
    }

    @Test
    fun `returns non-redirect 3xx responses unchanged`() = runTest {
        val fake = FakeHttp()
        fake.routeText(
            "https://api.alpha.example/cached",
            "",
            304,
            mapOf("Location" to "/ignored"),
        )
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        val reply = http.send(Request("https://api.alpha.example/cached"))
        assertEquals(304, reply.status)
        assertEquals(1, fake.requests.size)
        reply.close()
    }

    @Test
    fun `refuses request header names or values containing line breaks`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        val badHeaders =
            listOf(
                mapOf("X-Bad\r\nInject" to "1"),
                mapOf("X-Bad\nName" to "1"),
                mapOf("X-Test" to "value\r\nX-Injected: yes"),
                mapOf("X-Test" to "value\nnext"),
                mapOf("X-Test" to "value\rnext"),
            )
        for (headers in badHeaders) {
            val e =
                assertFailsWith<HttpFailed> {
                    http.send(Request("https://api.alpha.example/ok", headers = headers))
                }
            assertEquals(HttpFailed.Reason.BLOCKED, e.reason)
        }
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `drops host, connection, content-length, transfer-encoding, and proxy headers`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        http
            .send(
                Request(
                    "https://api.alpha.example/ok",
                    headers =
                        mapOf(
                            "Host" to "other.example",
                            "Connection" to "keep-alive",
                            "Content-Length" to "999",
                            "Transfer-Encoding" to "chunked",
                            "Proxy-Authorization" to "Basic abc",
                            "proxy-custom" to "1",
                            "Accept" to "application/json",
                        ),
                ),
            )
            .close()
        val sent = fake.requests.single()
        assertNull(sent.headerIgnoreCase("host"))
        assertNull(sent.headerIgnoreCase("connection"))
        assertNull(sent.headerIgnoreCase("content-length"))
        assertNull(sent.headerIgnoreCase("transfer-encoding"))
        assertNull(sent.headerIgnoreCase("proxy-authorization"))
        assertNull(sent.headerIgnoreCase("proxy-custom"))
        assertEquals("application/json", sent.headerIgnoreCase("accept"))
    }

    @Test
    fun `adds default User-Agent when absent and keeps a custom one`() = runTest {
        val fake = FakeHttp { FakeReply.text("ok") }
        val http = GuardedHttp(fake, listOf("api.alpha.example"))
        http.send(Request("https://api.alpha.example/a")).close()
        assertEquals("media-library/1", fake.requests[0].headerIgnoreCase("user-agent"))

        http
            .send(
                Request(
                    "https://api.alpha.example/b",
                    headers = mapOf("User-Agent" to "custom-client/2"),
                ),
            )
            .close()
        assertEquals("custom-client/2", fake.requests[1].headerIgnoreCase("user-agent"))
        assertEquals(
            1,
            fake.requests[1].headers.keys.count { it.equals("user-agent", ignoreCase = true) },
        )
    }
}
