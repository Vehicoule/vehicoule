package org.vehicoule.engine.plugins

import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.Problem
import org.vehicoule.engine.HttpFailed

class CataloguesTest {
    private val db = TempDb()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `verifies catalogue format, Ed25519 signature over exact bytes, and relative same-host plugin files`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://cat.example/v1/catalogue.json"
            val alpha = CataloguePluginSpec(id = "alpha", file = "files/alpha.js")
            val escaped =
                CataloguePluginSpec(
                    id = "escaped",
                    file = "https://other.example/escaped.js",
                    serveFile = false,
                )
            serveCatalogue(http, url, "Cat", key, listOf(alpha, escaped))
            val badFormatUrl = "https://badformat.example/catalogue.json"
            serveCatalogue(http, badFormatUrl, "Bad", key, emptyList(), format = 2)

            db.withPlugins(http) { plugins, _ ->
                assertIs<Answer.Failed>(plugins.addCatalogue(badFormatUrl))

                val added = assertIs<Answer.Ok<Catalogue>>(plugins.addCatalogue(url)).value
                assertEquals(Catalogue(url, "Cat", ours = false), added)

                val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                val alphaAvail = avail.first { it.info.id == "alpha" }
                assertEquals(Answer.Ok(Unit), plugins.install(alphaAvail))
                assertTrue(http.requests.any { it.url == "https://cat.example/v1/files/alpha.js" })

                // A file pointing at another host is either left out or refused without contacting
                // it.
                val escapedAvail = avail.firstOrNull { it.info.id == "escaped" }
                if (escapedAvail != null) {
                    assertIs<Answer.Failed>(plugins.install(escapedAvail))
                }
                assertTrue(http.requests.none { "other.example" in it.url })
            }
        }

    @Test
    fun `fetches catalogues through GuardedHttp on their own host and rejects catalogues over 1 MB`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val otherUrl = "https://other.example/catalogue.json"
            serveCatalogue(http, otherUrl, "Other", key, emptyList())
            http.routeText(
                "https://cat.example/redirect.json",
                "",
                status = 302,
                headers = mapOf("Location" to otherUrl),
            )
            val hugeUrl = "https://huge.example/catalogue.json"
            serveCatalogue(
                http,
                hugeUrl,
                "Huge",
                key,
                emptyList(),
                extraPadding = "a".repeat(1024 * 1024 + 1024),
            )

            db.withPlugins(http) { plugins, _ ->
                assertIs<Answer.Failed>(plugins.addCatalogue("http://cat.example/catalogue.json"))
                assertIs<Answer.Failed>(plugins.addCatalogue("https://127.0.0.1/catalogue.json"))
                assertTrue(http.requests.isEmpty())

                assertIs<Answer.Failed>(plugins.addCatalogue("https://cat.example/redirect.json"))
                assertTrue(http.requests.none { "other.example" in it.url })

                assertIs<Answer.Failed>(plugins.addCatalogue(hugeUrl))
            }
        }

    @Test
    fun `refuses plugin files with wrong byte length, wrong sha256, or size over 2 MB`() =
        runBlocking {
            val key = SigningKey()
            val http = FakeHttp()
            val url = "https://cat.example/catalogue.json"
            val baseCode = makePluginJs("wronglen").encodeToByteArray()
            val wrongLen =
                CataloguePluginSpec(
                    id = "wronglen",
                    code = baseCode,
                    declaredBytes = baseCode.size + 10,
                )
            val wrongHash =
                CataloguePluginSpec(
                    id = "wronghash",
                    declaredSha256 = "0".repeat(64),
                )
            val giantBody =
                (makePluginJs("giant") + "\n//" + "x".repeat(2 * 1024 * 1024 + 1024))
                    .encodeToByteArray()
            val giant = CataloguePluginSpec(id = "giant", code = giantBody)
            serveCatalogue(http, url, "Cat", key, listOf(wrongLen, wrongHash, giant))

            db.withPlugins(http) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
                val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                for (id in listOf("wronglen", "wronghash", "giant")) {
                    val entry = avail.firstOrNull { it.info.id == id }
                    if (entry != null) {
                        assertIs<Answer.Failed>(plugins.install(entry), id)
                    }
                }
                assertTrue(plugins.installed.value.isEmpty())
            }
        }

    @Test
    fun `lists ours first with ours true and trusts its pinned key over the key in the file`() =
        runBlocking {
            val ourKey = SigningKey()
            val otherKey = SigningKey()
            val http = FakeHttp()
            val oursUrl = "https://ours.example/catalogue.json"
            val otherUrl = "https://other.example/catalogue.json"
            val ours = OurCatalogue(oursUrl, "Ours", ourKey.publicKeyBase64)

            // File declares otherKey in JSON, but is signed by ourKey: pinned key must win.
            serveCatalogue(
                http,
                oursUrl,
                "Ours",
                ourKey,
                listOf(CataloguePluginSpec(id = "alpha")),
                fileKey = otherKey.publicKeyBase64,
            )
            serveCatalogue(http, otherUrl, "Other", otherKey, emptyList())

            db.withPlugins(http, ours) { plugins, _ ->
                val list1 = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(listOf("alpha"), list1.map { it.info.id })

                assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))
                val cats = plugins.catalogues.await { it.size == 2 }
                assertEquals(oursUrl, cats[0].url)
                assertTrue(cats[0].ours)
                assertEquals(otherUrl, cats[1].url)
                assertFalse(cats[1].ours)

                // Now sign ours with otherKey (matching file's JSON key, not
                // OurCatalogue.publicKey): must be refused.
                serveCatalogue(
                    http,
                    oursUrl,
                    "Ours",
                    otherKey,
                    listOf(CataloguePluginSpec(id = "tampered")),
                    fileKey = otherKey.publicKeyBase64,
                )
                val list2 = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertTrue(list2.none { it.info.id == "tampered" })
            }
        }

    @Test
    fun `remembers a catalogue key on addCatalogue and refuses later answers signed by another key`() =
        runBlocking {
            val key1 = SigningKey()
            val key2 = SigningKey()
            val http = FakeHttp()
            val url = "https://other.example/catalogue.json"
            serveCatalogue(http, url, "Other", key1, listOf(CataloguePluginSpec(id = "alpha")))

            db.withPlugins(http) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
                val first = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(listOf("alpha"), first.map { it.info.id })

                // Catalogue swaps to key2 and signs with key2: must be refused.
                serveCatalogue(http, url, "Other", key2, listOf(CataloguePluginSpec(id = "beta")))
                assertIs<Answer.Failed>(plugins.available())
            }

            // Remembered key survives a restart.
            db.reopen()
            db.withPlugins(http) { plugins, _ ->
                plugins.catalogues.await { it.any { c -> c.url == url } }
                assertIs<Answer.Failed>(plugins.available())

                serveCatalogue(http, url, "Other", key1, listOf(CataloguePluginSpec(id = "gamma")))
                val ok = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(listOf("gamma"), ok.map { it.info.id })
            }
        }

    @Test
    fun `refuses catalogues with missing, wrong, or malformed signatures`() = runBlocking {
        val key = SigningKey()
        val otherKey = SigningKey()
        val http = FakeHttp()

        val noSig = "https://nosig.example/catalogue.json"
        serveCatalogue(http, noSig, "NoSig", key, emptyList(), serveSig = false)

        val wrongSig = "https://wrongsig.example/catalogue.json"
        serveCatalogue(
            http,
            wrongSig,
            "WrongSig",
            key,
            emptyList(),
            sigOverride = otherKey.signBase64("different bytes".encodeToByteArray()),
        )

        val badSig = "https://badsig.example/catalogue.json"
        serveCatalogue(http, badSig, "BadSig", key, emptyList(), sigOverride = "not!!!base64")

        val badKey = "https://badkey.example/catalogue.json"
        serveCatalogue(
            http,
            badKey,
            "BadKey",
            key,
            emptyList(),
            fileKey = Base64.getEncoder().encodeToString(ByteArray(16)),
        )

        db.withPlugins(http) { plugins, _ ->
            for (url in listOf(noSig, wrongSig, badSig, badKey)) {
                assertIs<Answer.Failed>(plugins.addCatalogue(url), url)
            }
            assertTrue(plugins.catalogues.value.isEmpty())
        }
    }

    @Test
    fun `removing a catalogue keeps its installed plugins, and ours cannot be removed`() =
        runBlocking {
            val ourKey = SigningKey()
            val otherKey = SigningKey()
            val http = FakeHttp()
            val oursUrl = "https://ours.example/catalogue.json"
            val otherUrl = "https://other.example/catalogue.json"
            val ours = OurCatalogue(oursUrl, "Ours", ourKey.publicKeyBase64)
            serveCatalogue(http, oursUrl, "Ours", ourKey, emptyList())
            serveCatalogue(http, otherUrl, "Other", otherKey, listOf(CataloguePluginSpec("alpha")))

            db.withPlugins(http, ours) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))
                val alpha =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single {
                        it.info.id == "alpha"
                    }
                assertEquals(Answer.Ok(Unit), plugins.install(alpha))

                plugins.removeCatalogue(otherUrl)
                plugins.catalogues.await { it.none { c -> c.url == otherUrl } }
                assertEquals(listOf("alpha"), plugins.installed.value.map { it.info.id })
                assertNotNull(plugins.plugin("alpha"))

                plugins.removeCatalogue(oursUrl)
                assertTrue(plugins.catalogues.value.any { it.url == oursUrl && it.ours })
            }
        }

    @Test
    fun `does not contact the network before a suspend function is called`() = runBlocking {
        val key = SigningKey()
        val http = FakeHttp()
        val ours = OurCatalogue("https://ours.example/catalogue.json", "Ours", key.publicKeyBase64)

        db.withPlugins(http, ours) { plugins, _ ->
            plugins.catalogues.await { it.any { c -> c.ours } }
            assertEquals(emptyList(), plugins.installed.value)
            assertEquals(emptyMap(), plugins.abilities.value)
            assertEquals(null, plugins.plugin("anything"))
            assertTrue(http.requests.isEmpty())
        }
    }

    @Test
    fun `available fetches all catalogues concurrently and one failing catalogue does not hide others`() =
        runBlocking {
            val key1 = SigningKey()
            val key2 = SigningKey()
            val http = FakeHttp()
            val oursUrl = "https://ours.example/catalogue.json"
            val otherUrl = "https://other.example/catalogue.json"
            val ours = OurCatalogue(oursUrl, "Ours", key1.publicKeyBase64)

            val oursBytes =
                serveCatalogue(http, oursUrl, "Ours", key1, listOf(CataloguePluginSpec("alpha")))
            val otherBytes =
                serveCatalogue(http, otherUrl, "Other", key2, listOf(CataloguePluginSpec("beta")))

            db.withPlugins(http, ours) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))

                // Gate ours until other's request has arrived: sequential fetching would time out.
                val otherArrived = CompletableDeferred<Unit>()
                http.route(oursUrl) {
                    otherArrived.await()
                    FakeReply.bytes(oursBytes)
                }
                http.route(otherUrl) {
                    otherArrived.complete(Unit)
                    FakeReply.bytes(otherBytes)
                }
                val both =
                    withTimeout(5_000) {
                        assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                    }
                assertEquals(setOf("alpha", "beta"), both.map { it.info.id }.toSet())

                // One failing catalogue does not hide the other.
                http.routeFailure(oursUrl, HttpFailed.Reason.OFFLINE)
                val partial = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(listOf("beta"), partial.map { it.info.id })
            }
        }

    @Test
    fun `available returns the first problem when every catalogue fails`() = runBlocking {
        val key1 = SigningKey()
        val key2 = SigningKey()
        val http = FakeHttp()
        val oursUrl = "https://ours.example/catalogue.json"
        val otherUrl = "https://other.example/catalogue.json"
        val ours = OurCatalogue(oursUrl, "Ours", key1.publicKeyBase64)
        serveCatalogue(http, otherUrl, "Other", key2, emptyList())

        db.withPlugins(http, ours) { plugins, _ ->
            assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))
            http.routeFailure(oursUrl, HttpFailed.Reason.OFFLINE)
            http.routeFailure(otherUrl, HttpFailed.Reason.TIMEOUT)
            assertEquals(Answer.Failed(Problem.OFFLINE), plugins.available())
        }
    }

    @Test
    fun `available leaves out non-contract-1 plugins and invalid entries`() = runBlocking {
        val key = SigningKey()
        val http = FakeHttp()
        val url = "https://cat.example/catalogue.json"
        val maxId = "a".repeat(40)
        val entries =
            listOf(
                CataloguePluginSpec(id = "good-1", recommended = true),
                CataloguePluginSpec(id = maxId),
                CataloguePluginSpec(id = "future", contract = 2),
                CataloguePluginSpec(id = "Bad_Id"),
                CataloguePluginSpec(id = ""),
                CataloguePluginSpec(id = "a".repeat(41)),
                CataloguePluginSpec(id = "no-hosts", hosts = emptyList()),
                CataloguePluginSpec(id = "star", hosts = listOf("*")),
                CataloguePluginSpec(id = "star-tld", hosts = listOf("*.com")),
                CataloguePluginSpec(id = "local", hosts = listOf("localhost")),
                CataloguePluginSpec(id = "ip-host", hosts = listOf("127.0.0.1")),
                CataloguePluginSpec(id = "no-dot", hosts = listOf("intranet")),
            )
        serveCatalogue(http, url, "Cat", key, entries)

        db.withPlugins(http) { plugins, _ ->
            assertIs<Answer.Ok<*>>(plugins.addCatalogue(url))
            val avail = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
            assertEquals(listOf("good-1", maxId), avail.map { it.info.id })
            assertTrue(avail[0].recommended)
            assertFalse(avail[1].recommended)
        }
    }

    @Test
    fun `available deduplicates by installed catalogue first, else first catalogue, and includes installed plugins`() =
        runBlocking {
            val key1 = SigningKey()
            val key2 = SigningKey()
            val http = FakeHttp()
            val oursUrl = "https://ours.example/catalogue.json"
            val otherUrl = "https://other.example/catalogue.json"
            val ours = OurCatalogue(oursUrl, "Ours", key1.publicKeyBase64)

            serveCatalogue(
                http,
                oursUrl,
                "Ours",
                key1,
                listOf(CataloguePluginSpec("alpha", version = 1)),
            )
            serveCatalogue(
                http,
                otherUrl,
                "Other",
                key2,
                listOf(CataloguePluginSpec("alpha", version = 2)),
            )

            db.withPlugins(http, ours) { plugins, _ ->
                assertIs<Answer.Ok<*>>(plugins.addCatalogue(otherUrl))
                // Not installed yet: first catalogue (ours) wins.
                val before = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(1, before.size)
                assertEquals(oursUrl, before.single().catalogue)
                assertEquals(1, before.single().info.version)

                // Install alpha from other (temporarily absent from ours).
                serveCatalogue(http, oursUrl, "Ours", key1, emptyList())
                val fromOther =
                    assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value.single()
                assertEquals(otherUrl, fromOther.catalogue)
                assertEquals(Answer.Ok(Unit), plugins.install(fromOther))

                // Put alpha back in ours: installed catalogue (other) now wins, and alpha is still
                // listed.
                serveCatalogue(
                    http,
                    oursUrl,
                    "Ours",
                    key1,
                    listOf(CataloguePluginSpec("alpha", version = 1)),
                )
                val after = assertIs<Answer.Ok<List<AvailablePlugin>>>(plugins.available()).value
                assertEquals(1, after.size)
                assertEquals(otherUrl, after.single().catalogue)
                assertEquals(2, after.single().info.version)
            }
        }
}
