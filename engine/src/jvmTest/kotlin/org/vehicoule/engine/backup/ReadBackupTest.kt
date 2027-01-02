package org.vehicoule.engine.backup

import java.util.zip.GZIPInputStream
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.vehicoule.api.Answer
import org.vehicoule.api.BackupPlugin
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Tags
import org.vehicoule.engine.makeList
import org.vehicoule.engine.seeds
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.allocated
import org.vehicoule.engine.sharing.assertSameContent
import org.vehicoule.engine.sharing.deflated
import org.vehicoule.engine.sharing.example
import org.vehicoule.engine.sharing.ok
import org.vehicoule.engine.sharing.text

/** Rules 9 and 13: what a backup says before anything is done with it, and what is refused. */
class ReadBackupTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    private suspend fun filled(): ByteArray {
        phone.fill()
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        return backup
    }

    /** Neither reads it nor lets it in, and nothing moves. */
    private suspend fun LocalEngine.refuses(file: ByteArray, name: String) {
        val before = other.dump()
        assertIs<Answer.Failed>(settings.readBackup(file), name)
        assertIs<Answer.Failed>(settings.restore(file), name)
        assertSameContent(before, other.dump(), name)
    }

    @Test
    fun `it says when it was made and what it holds, and changes nothing`() = runBlocking {
        phone.fill()
        lateinit var backup: ByteArray
        val start = System.currentTimeMillis()
        phone.run { backup = settings.backup() }
        val end = System.currentTimeMillis()
        val items = phone.whatTheUserHas().getValue("items").size
        phone.http.clearRecorded()
        other.run {
            val before = other.dump()
            val summary = settings.readBackup(backup).ok()
            assertTrue(summary.madeAtMs in start..end, "${summary.madeAtMs}")
            assertEquals(items, summary.items)
            assertEquals(2, summary.lists)
            assertEquals(
                listOf(
                    BackupPlugin("south", "South", null),
                    BackupPlugin("north", "North", CatalogueUrl),
                ),
                summary.plugins,
            )
            assertEquals(listOf(CatalogueUrl), summary.catalogues)
            assertSameContent(before, other.dump())
            assertEquals(emptyMap(), other.backups.list())
            assertEquals(emptyList(), other.http.requests.map { it.url })
        }
    }

    @Test
    fun `restoring installs no plugin, adds no catalogue and asks nobody`() = runBlocking {
        val backup = filled()
        other.run {
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            assertTrue(tracks().isNotEmpty())
            assertEquals(emptyList(), plugins.installed.value)
            assertEquals(emptyList(), plugins.catalogues.value)
        }
        val content = other.dump()
        for (table in
            listOf(
                "plugin",
                "plugin_version",
                "catalogue",
                "folder",
                "file",
                "setting",
            )) assertEquals(emptyList(), content.getValue(table), table)
        assertEquals(emptyList(), other.http.requests.map { it.url })
    }

    @Test
    fun `a newer one is refused`() = runBlocking {
        val json = Json.parseToJsonElement(gunzip(filled())).jsonObject
        assertEquals(JsonPrimitive(1), json["format"])
        other.run {
            assertIs<Answer.Ok<*>>(settings.readBackup(gzip("$json")))
            for (format in listOf("2", "99999999999", "\"1\"", "null", "-1")) refuses(
                gzip("${JsonObject(json + ("format" to Json.parseToJsonElement(format)))}"),
                format,
            )
            refuses(gzip("${JsonObject(json - "format")}"), "without a format")
        }
    }

    @Test
    fun `what is not a backup is refused, a shared list included`() = runBlocking {
        phone.run {
            val list =
                library.makeList(
                    Universe.MUSIC,
                    "Mine",
                    example("playlist of fifty").items,
                )
            val shared = library.shareList(list).ok().text().encodeToByteArray()
            other.run {
                for ((name, file) in
                    mapOf(
                        "nothing" to ByteArray(0),
                        "a list" to shared,
                        "a compressed list" to deflated(shared),
                        "a zipped list" to gzip(shared.decodeToString()),
                        "a picture" to "\u0089PNG\r\n\u001a\n".encodeToByteArray(),
                        "an empty zip" to gzip(""),
                        "null" to gzip("null"),
                        "a table" to gzip("[]"),
                        "an empty object" to gzip("{}"),
                        "a deep one" to gzip("[".repeat(1_000_000)),
                        "a deep one inside" to
                            gzip("""{"format":1,"zz":""" + "[".repeat(1_000_000)),
                        "a header only" to gzip("").copyOf(10),
                    )) refuses(file, name)
            }
        }
    }

    @Test
    fun `one cut anywhere is refused`() = runBlocking {
        val backup = filled()
        other.run {
            assertIs<Answer.Ok<*>>(settings.readBackup(backup))
            for (size in
                listOf(
                    1,
                    5,
                    11,
                    backup.size / 3,
                    backup.size / 2,
                    backup.size - 9,
                    backup.size - 1,
                )) refuses(backup.copyOf(size), "$size bytes")
        }
    }

    @Test
    fun `one damaged anywhere is refused`() = runBlocking {
        val backup = filled()
        val text = gunzip(backup)
        other.run {
            assertIs<Answer.Ok<*>>(settings.readBackup(backup))
            for (seed in seeds(40)) {
                val random = Random(seed)
                val damaged = backup.copyOf()
                val at = random.nextInt(10, damaged.size)
                damaged[at] = (damaged[at].toInt() xor (1 shl random.nextInt(8))).toByte()
                // A few bits mean nothing: it is then the same backup.
                val harmless =
                    runCatching {
                        GZIPInputStream(damaged.inputStream()).readBytes().decodeToString()
                    }
                        .getOrNull() == text
                if (!harmless) refuses(damaged, "seed $seed, byte $at")
            }
        }
    }

    @Test
    fun `live IDs are never aliases and impossible dates cannot pin progress`() = runBlocking {
        val head =
            """{"format":1,"madeAtMs":1,"items":[{"id":"a","u":"m","k":"t","t":"A"},{"id":"b","u":"m","k":"t","t":"B"}],"""
        other.run {
            for (bad in
                listOf(
                    """"merged":[{"old":"a","new":"b"},{"old":"b","new":"a"}]""",
                    """"merged":[{"old":"c","new":"a"},{"old":"c","new":"b"}]""",
                    """"progress":[{"item":"a","fraction":0.5,"updatedAtMs":9223372036854775807}]""",
                    """"plays":[{"item":"a","startedAtMs":9223372036854775807,"playedMs":12}]""",
                    """"marks":[{"item":"a","likedAtMs":9223372036854775807}]""",
                    """"lists":[{"id":"l","title":"List","universe":"v","createdAtMs":1,"updatedAtMs":1,"entries":[{"id":"e","item":"a","addedAtMs":1}]}]""",
                    """"lists":[{"id":"a","title":"List","universe":"m","createdAtMs":1,"updatedAtMs":1,"entries":[]}]""",
                    """"merged":[{"old":"c","new":"a"}],"lists":[{"id":"c","title":"List","universe":"m","createdAtMs":1,"updatedAtMs":1,"entries":[]}]""",
                )) refuses(gzip("$head$bad}"), bad)
        }
    }

    @Test
    fun `an ID that says something else here is refused`() = runBlocking {
        fun list(id: String) =
            """"lists":[{"id":"$id","title":"List","universe":"m","createdAtMs":1,"updatedAtMs":1,"entries":[]}]"""
        fun file(item: String, more: String) =
            gzip(
                """{"format":1,"madeAtMs":1,"items":[{"id":"$item","u":"m","k":"t","t":"$item"}],$more}""",
            )
        other.run {
            val first = file("a", """"merged":[{"old":"b","new":"a"}],${list("l")}""")
            assertEquals(Answer.Ok(Unit), settings.restore(first))
            val before = other.dump()
            for (bad in
                listOf(
                    file("c", list("a")),
                    file("c", list("b")),
                    file("l", list("m")),
                    file("c", """"merged":[{"old":"l","new":"c"}]"""),
                )) {
                assertIs<Answer.Failed>(settings.restore(bad))
                assertSameContent(before, other.dump(), gunzip(bad))
            }
            assertEquals(Answer.Ok(Unit), settings.restore(first))
        }
    }

    @Test
    fun `a real description with a nested unknown field is bounded`() = runBlocking {
        val nested = "[".repeat(5000) + "0" + "]".repeat(5000)
        val file =
            gzip(
                """{"format":1,"madeAtMs":1,"items":[{"id":"a","u":"m","k":"t","t":"A","extra":$nested}]}""",
            )
        other.run { refuses(file, "deep description") }
    }

    @Test
    fun `invalid UTF8 never becomes a different ID and split characters stay intact`() =
        runBlocking {
            val head = """{"format":1,"madeAtMs":1,"items":[{"id":""""
            val tail = """","u":"m","k":"t","t":"A"}]}"""
            val prefix = head.padStart(8191).encodeToByteArray()
            fun file(id: ByteArray) = gzip { it.write(prefix + id + tail.encodeToByteArray()) }
            other.run {
                assertEquals(1, settings.readBackup(file("雨".encodeToByteArray())).ok().items)
                refuses(file(byteArrayOf(-1)), "invalid byte")
            }
        }

    @Test
    fun `one that inflates over two hundred megabytes is refused`() = runBlocking {
        val text = gunzip(filled())
        val spaces = ByteArray(1 shl 20) { ' '.code.toByte() }
        fun padded(megabytes: Int) = gzip { out ->
            repeat(megabytes) { out.write(spaces) }
            out.write(text.encodeToByteArray())
        }
        other.run {
            // The spaces are not what is wrong with it.
            assertIs<Answer.Ok<*>>(settings.readBackup(padded(10)))
            val bomb = padded(201)
            val used = allocated { assertIs<Answer.Failed>(settings.readBackup(bomb)) }
            assertTrue(used < 64L shl 20, "$used bytes allocated while reading padding")
            refuses(bomb, "201 MB")
        }
    }

    @Test
    fun `a backup up to one day ahead is accepted and further ahead is refused`() = runBlocking {
        val backup = filled()
        val root = Json.parseToJsonElement(gunzip(backup)).jsonObject
        fun shifted(deltaMs: Long) =
            gzip(
                "${JsonObject(root + ("madeAtMs" to JsonPrimitive(System.currentTimeMillis() + deltaMs)))}",
            )
        other.run {
            val slight = shifted(5_000)
            assertIs<Answer.Ok<*>>(settings.readBackup(slight))
            assertEquals(Answer.Ok(Unit), settings.restore(slight))
            assertIs<Answer.Ok<*>>(settings.readBackup(shifted(23L * 3_600_000L)))
            refuses(shifted(25L * 3_600_000L), "25 hours ahead")
        }
    }

    @Test
    fun `a clock step-back does not lock out restoring an older valid backup`() = runBlocking {
        val backup = filled()
        other.run { library.like(online("t2", "帰り道"), true) }
        other.sql("UPDATE mark SET liked_at_ms = ?", System.currentTimeMillis() + 60_000)
        other.run { assertEquals(Answer.Ok(Unit), settings.restore(backup)) }
    }

    @Test
    fun `dirty tags or odd database rows never break backup or lock out restore`() = runBlocking {
        val validBackup = filled()
        other.folders.put(
            "/m",
            "bad.mp3",
            Tags(title = "\u0000", durationMs = 120_000),
        )
        other.run {
            library.addFolder("/m", "Music")
            library.like(online("t2", "Clean"), true)
            library.like(online("t3", "Odd"), true)
        }
        // Even pre-existing odd rows in SQLite must not make backup unreadable or block restore.
        other.sql("UPDATE item SET title = char(1) WHERE id = ?", online("t3", "Odd").id.value)
        other.sql("INSERT INTO user_list VALUES ('odd-list', 'music', '', 1, 1)")
        other.sql(
            "INSERT INTO source VALUES ('north', 'bad\u202eid', ?, 'origin')",
            online("t2", "Clean").id.value,
        )
        other.sql("UPDATE mark SET liked_at_ms = ?", System.currentTimeMillis() + 10L * 86_400_000L)
        other.run {
            val own = settings.backup()
            assertIs<Answer.Ok<*>>(settings.readBackup(own))
            assertEquals(Answer.Ok(Unit), settings.restore(validBackup))
        }
    }

    @Test
    fun `a deep unknown field at the root and an oversized list are refused`() = runBlocking {
        val nested = "[".repeat(1_000) + "0" + "]".repeat(1_000)
        val deep = gzip("""{"format":1,"madeAtMs":1,"items":[],"zz":$nested}""")
        val manyCatalogues =
            gzip(
                """{"format":1,"madeAtMs":1,"items":[],"catalogues":[${(1..1_001).joinToString(",") { "\"https://c.example/$it\"" }}]}""",
            )
        val objects = "{},".repeat(1_000_000) + "{}"
        val wide =
            gzip(
                """{"format":1,"madeAtMs":1,"items":[{"id":"a","u":"m","k":"t","t":"A","zz":[$objects]}]}""",
            )
        // The same key, written so that it cannot be recognised before the parser.
        val hidden = gzip("""{"format":1,"madeAtMs":1,"\u0069tems":[]}""")
        val long = gzip("""{"format":1,"madeAtMs":1,"items":[],"zz":"${"a".repeat(2 shl 20)}"}""")
        other.run {
            val used = allocated { refuses(wide, "an item with a million values") }
            assertTrue(used < 64L shl 20, "$used bytes allocated for one item")
            refuses(hidden, "an escaped key")
            refuses(long, "an endless text")
            refuses(deep, "deep unknown root field")
            refuses(manyCatalogues, "oversized catalogues list")
        }
    }

    @Test
    fun `a format that is a huge table is refused without reading it whole`() = runBlocking {
        // 4 MB of JSON, 2 million values. The limit lets fifty times more through.
        val part = "0,".repeat(1 shl 16).encodeToByteArray()
        val file = gzip { out ->
            out.write("""{"format":[""".encodeToByteArray())
            repeat(32) { out.write(part) }
            out.write("""0],"madeAtMs":1,"items":[]}""".encodeToByteArray())
        }
        phone.run {
            val asked = allocated { assertIs<Answer.Failed>(settings.readBackup(file)) }
            assertTrue(asked < 64L shl 20, "${file.size} bytes asked for ${asked shr 20} MB")
        }
    }

    @Test
    fun `a number of millions of digits is refused without reading it whole`() = runBlocking {
        val part = "1".repeat(1 shl 16).encodeToByteArray()
        val file = gzip { out ->
            out.write("""{"format":""".encodeToByteArray())
            repeat(256) { out.write(part) }
            out.write(""","madeAtMs":1,"items":[]}""".encodeToByteArray())
        }
        phone.run {
            val asked = allocated { assertIs<Answer.Failed>(settings.readBackup(file)) }
            assertTrue(asked < 32L shl 20, "${file.size} bytes asked for ${asked shr 20} MB")
        }
    }
}
