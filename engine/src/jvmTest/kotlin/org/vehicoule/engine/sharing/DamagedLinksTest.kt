package org.vehicoule.engine.sharing

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Received
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.makeList
import org.vehicoule.engine.seeds

/** Rule 4: a link comes from anybody. What cannot be read is an answer. */
class DamagedLinksTest {
    private val phone = Phone()
    private val good = example("track with everything").link
    private val payload = good.removePrefix(LinkStart)

    @AfterTest fun clean() = phone.close()

    private suspend fun LocalEngine.refuses(link: String) {
        assertIs<Answer.Failed>(library.receive(link), link.take(200))
    }

    @Test
    fun `both forms are read, with spaces around`() = runBlocking {
        phone.run {
            val expected = library.receive(good).ok()
            assertEquals("Low Water", expected.items.single().title)
            for (link in
                listOf("  $good", "$good\n", "\t\r\n $good \n", "vehicoule://open#1$payload")) {
                assertEquals(expected, library.receive(link).ok(), link)
            }
            assertEquals(expected, library.receive(" vehicoule://open#1$payload\n").ok())
        }
    }

    @Test
    fun `anything else is refused, a newer version included`() = runBlocking {
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            for (link in
                listOf(
                    "",
                    " ",
                    "hello",
                    payload,
                    "#1$payload",
                    LinkStart,
                    "vehicoule://open#1",
                    "https://vehicoule.github.io/",
                    "https://vehicoule.github.io/$payload",
                    "https://vehicoule.github.io/#2$payload",
                    "https://vehicoule.github.io/#$payload",
                    "vehicoule://open#2$payload",
                    "vehicoule://play#1$payload",
                    "http://vehicoule.github.io/#1$payload",
                    "https://other.example/#1$payload",
                    "https://vehicoule.github.io.other.example/#1$payload",
                    "https://vehicoule.github.io@other.example/#1$payload",
                    "https://other.example/https://vehicoule.github.io/#1$payload",
                    "$LinkStart!$payload",
                    "$LinkStart$payload é",
                )) refuses(link)
        }
    }

    @Test
    fun `a link cut anywhere is refused`() = runBlocking {
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            // The last bytes may only say that it ends: without them it could still be read.
            for (length in 0..payload.length - 4) refuses(LinkStart + payload.take(length))
            for (length in payload.length - 3..<payload.length) assertAnswer(
                library.receive(LinkStart + payload.take(length)),
            )
        }
    }

    @Test
    fun `random damage is an answer`() = runBlocking {
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            val letters = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'
            for (seed in seeds(20)) {
                val random = Random(seed)
                repeat(20) {
                    val changed = payload.toCharArray()
                    repeat(random.nextInt(1, 4)) {
                        changed[random.nextInt(changed.size)] = letters.random(random)
                    }
                    assertAnswer(library.receive(LinkStart + String(changed)), "seed $seed")
                    val noise = random.nextBytes(random.nextInt(1, 200))
                    assertAnswer(library.receive(linkOfDeflated(noise)), "seed $seed")
                    assertAnswer(library.receive(noise), "seed $seed")
                }
            }
        }
    }

    /** Coming back at all is the point: an exception would have ended the test. */
    private fun assertAnswer(answer: Answer<Received>, message: String = "") {
        if (answer is Answer.Ok)
            for (item in answer.value.items) {
                assertTrue(item.title.isNotEmpty(), message)
                assertTrue((item.durationMs ?: 0) >= 0, message)
            }
    }

    /** Each has a form that no item and no list has. */
    private val meaningless =
        listOf(
            "",
            " ",
            "null",
            "3",
            "\"u\"",
            "[]",
            "{}",
            "{",
            """{"t":"Neither an item nor a list"}""",
            """{"u":"m","k":"t"}""",
            """{"u":"m","k":"t","t":""}""",
            """{"u":"m","k":"t","t":"\u0000\u202e"}""",
            """{"u":"m","k":"t","t":5}""",
            """{"u":"m","k":"t","t":["x"]}""",
            """{"u":"m","k":"zz","t":"x"}""",
            """{"u":"zz","k":"t","t":"x"}""",
            """{"u":"m","t":"x"}""",
            """{"u":"m","k":"t","t":"x"""",
            """{"t":"x","e":5}""",
            """{"t":"x","e":{"u":"m","k":"t","t":"x"}}""",
            "[".repeat(200_000),
            "{\"a\":".repeat(100_000),
            """{"u":"m","k":"t","t":"x","c":""" + "[".repeat(200_000),
        )

    private fun gzipped(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    @Test
    fun `what is not a description is refused, in a link and in a file`() = runBlocking {
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            for (json in meaningless) {
                refuses(linkOf(json))
                val bytes = json.encodeToByteArray()
                for (file in listOf(bytes, deflated(bytes), gzipped(bytes))) assertIs<
                    Answer.Failed,
                >(
                    library.receive(file),
                    json.take(100),
                )
            }
        }
    }

    @Test
    fun `values of the wrong kind never go further`() = runBlocking {
        val odd =
            listOf(
                """"l":-5""",
                """"l":1e999""",
                """"l":"long"""",
                """"l":99999999999999999999""",
                """"l":null""",
                """"y":-1""",
                """"y":99999999999""",
                """"c":"Ana"""",
                """"c":[1,null,{},[],"",true]""",
                """"i":[]""",
                """"i":{"isrc":5,"upc":null}""",
                """"p":{}""",
                """"n":-1,"g":1.5,"x":"many"""",
                """"s":"zz"""",
                """"s":3""",
                """"t":"twice"""",
                """"zz":""" + "[".repeat(100_000) + "]".repeat(100_000),
            )
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            for (extra in odd) {
                val json = """{"u":"m","k":"t","t":"x",$extra}"""
                for (link in listOf(linkOf(json), linkOf("""{"t":"Mine","e":[$json,5,null]}"""))) {
                    val answer = library.receive(link)
                    assertAnswer(answer, extra)
                    // It can be kept like any other.
                    if (answer is Answer.Ok) library.save(answer.value.items, true)
                }
            }
        }
    }

    @Test
    fun `texts are cleaned like those of a plugin`() = runBlocking {
        val hidden = """\u0000\n\u202e\u2066"""
        phone.run {
            val received =
                library
                    .receive(
                        linkOf(
                            """{"t":"Mi${hidden}ne","e":[{"u":"m","k":"t","t":"Low$hidden Water",""" +
                                """"c":["Ana$hidden Ferreira"],"p":"Low$hidden Tide",""" +
                                """"i":{"isrc":"ZZ${hidden}NOR2600001"}}]}""",
                        ),
                    )
                    .ok()
            assertEquals("Mine", received.title)
            val item = received.items.single()
            assertEquals("Low Water", item.title)
            assertEquals("Ana Ferreira", item.creators.single().name)
            assertEquals("Low Tide", item.parent?.title)
            assertEquals("ZZNOR2600001", item.codes.isrc)

            val long = "a".repeat(5_000)
            val cut =
                library.receive(linkOf("""{"u":"m","k":"t","t":"$long","c":["$long"]}""")).ok()
            assertEquals("a".repeat(1_000), cut.items.single().title)
            assertEquals("a".repeat(1_000), cut.items.single().creators.single().name)
        }
    }

    @Test
    fun `a code longer than the web page accepts or a list with broken entries is refused`() =
        runBlocking {
            val noise = Random(31).nextBytes(6000).toHexString()
            val link = linkOf("""{"u":"m","k":"t","t":"Good","extra":"$noise"}""")
            assertTrue(link.removePrefix(LinkStart).length > 4096)
            phone.run {
                refuses(link)
                refuses(linkOf("""{"t":"Mix","e":[{"u":"m","k":"t","t":"Good"},null]}"""))
                assertIs<Answer.Failed>(
                    library.receive("""{"v":1e0,"u":"m","k":"t","t":"Good"}""".encodeToByteArray()),
                )
            }
            Unit
        }

    @Test
    fun `a thousand items at most`() = runBlocking {
        fun list(count: Int) =
            List(count) { """{"u":"m","k":"t","t":"$it"}""" }
                .joinToString(",", """{"t":"x","e":[""", "]}")
        phone.run {
            assertEquals(1_000, library.receive(linkOf(list(1_000))).ok().items.size)
            refuses(linkOf(list(1_001)))
        }
    }

    @Test
    fun `one megabyte at most once inflated`() = runBlocking {
        fun json(size: Int) = """{"u":"m","k":"t","t":"x","zz":"${"a".repeat(size)}"}"""
        phone.run {
            assertEquals("x", library.receive(linkOf(json(900_000))).ok().items.single().title)
            refuses(linkOf(json(1_100_000)))
        }
    }

    @Test
    fun `a file requires version 1, holds up to ten thousand items and five megabytes`() =
        runBlocking {
            fun listFile(count: Int, version: String? = "1"): String {
                val prefix = if (version == null) "" else "\"v\":$version,"
                return List(count) { """{"u":"m","k":"t","t":"$it"}""" }
                    .joinToString(",", "{$prefix\"t\":\"x\",\"e\":[", "]}")
            }
            fun paddedFile(size: Int) =
                """{"v":1,"u":"m","k":"t","t":"x","zz":"${"a".repeat(size)}"}"""

            phone.run {
                for (badVersion in listOf(null, "0", "2", "-1", "\"1\"", "null")) {
                    val bytes = listFile(1, badVersion).encodeToByteArray()
                    for (file in listOf(bytes, deflated(bytes))) {
                        assertIs<Answer.Failed>(library.receive(file), "v=$badVersion")
                    }
                }
                val bigOk = paddedFile(4_500_000).encodeToByteArray()
                for (file in listOf(bigOk, deflated(bigOk))) {
                    assertEquals("x", library.receive(file).ok().items.single().title)
                }
                val tooBig = paddedFile(5_300_000).encodeToByteArray()
                for (file in listOf(tooBig, deflated(tooBig))) {
                    assertIs<Answer.Failed>(library.receive(file))
                }
                val tenThousand = listFile(10_000).encodeToByteArray()
                assertEquals(10_000, library.receive(tenThousand).ok().items.size)
                assertEquals(10_000, library.receive(deflated(tenThousand)).ok().items.size)
                val tooMany = listFile(10_001).encodeToByteArray()
                for (file in listOf(tooMany, deflated(tooMany))) {
                    assertIs<Answer.Failed>(library.receive(file))
                }
            }
        }

    @Test
    fun `a bomb is stopped while it inflates`() = runBlocking {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, Deflater(1, true)).use { deflater ->
            val spaces = ByteArray(1 shl 20) { ' '.code.toByte() }
            repeat(300) { deflater.write(spaces) }
            deflater.write("""{"u":"m","k":"t","t":"x"}""".encodeToByteArray())
        }
        val bomb = out.toByteArray()
        val link = linkOfDeflated(bomb)
        phone.run {
            assertEquals("Low Water", library.receive(good).ok().items.single().title)
            val used = allocated {
                refuses(link)
                assertIs<Answer.Failed>(library.receive(bomb))
            }
            assertTrue(used < 64L shl 20, "$used bytes for a link of ${link.length}")
        }
    }

    @Test
    fun `a file that is something else, or half there, is refused`() = runBlocking {
        phone.run {
            val list = library.makeList(Universe.MUSIC, "Mine", example("playlist of fifty").items)
            val link = library.shareList(list).ok()
            assertTrue(link.text().isNotEmpty())
            for (file in
                listOf(
                    ByteArray(0),
                    byteArrayOf(0),
                    byteArrayOf(0x1f, 0x8b.toByte()),
                    "\u0089PNG\r\n\u001a\n".encodeToByteArray(),
                    link.text().encodeToByteArray().let { it.copyOf(it.size / 2) },
                    settings.backup(),
                )) assertIs<Answer.Failed>(library.receive(file))
        }
    }
}
