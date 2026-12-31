package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Parent
import org.vehicoule.api.Source
import org.vehicoule.engine.itemId
import org.vehicoule.engine.library.album
import org.vehicoule.engine.library.person
import org.vehicoule.engine.library.track
import org.vehicoule.engine.online.awaitFirst
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent
import org.vehicoule.engine.sharing.ok
import org.vehicoule.engine.sharing.text

/** Rule 8: all that the user did, and nothing that belongs to the device. */
class BackupContentTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    @Test
    fun `an empty device gets back everything the user had and did`() = runBlocking {
        phone.fill()
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        val had = phone.whatTheUserHas()
        // So that an empty table never proves anything.
        assertEquals(emptySet(), had.filterValues { it.isEmpty() }.keys)
        other.run { assertEquals(Answer.Ok(Unit), settings.restore(backup)) }
        assertSameContent(had, other.whatTheUserHas())
    }

    @Test
    fun `no path, local cover, key, code, lyrics, page, queue or setting is in it`() = runBlocking {
        val filled = phone.fill()
        phone.run {
            val text = gunzip(settings.backup())
            for (word in listOf("Lumière", "Low Water", "Evenings", CatalogueUrl)) assertTrue(
                word in text,
                "$word is missing",
            )
            for (word in
                listOf("secret", "cover:", "file:", filled.catalogueKey, "audio/webm")) assertFalse(
                text.contains(word, ignoreCase = true),
                "$word is in the backup",
            )
            // Written with escapes, the same path would hide from the words above.
            val values = strings(Json.parseToJsonElement(text))
            assertEquals(emptyList(), values.filter { it.contains("secret", ignoreCase = true) })
            assertEquals(emptyList(), values.filter { it.startsWith("/") })
        }
    }

    @Test
    fun `private addresses and paths cannot leave through cover catalogue or source fields`() =
        runBlocking {
            val filled = phone.fill()
            phone.sql(
                "UPDATE item SET cover = 'https://host.example/img?key=secret', cover_small = 'https://secret@host.example/img'",
            )
            phone.sql("UPDATE catalogue SET url = 'https://cat.example/catalogue.json#secret'")
            for (id in
                listOf(
                    "/secret/song",
                    "content://secret/f",
                    "file:///secret",
                    "https://h.example/file?key=secret",
                )) phone.sql(
                "INSERT INTO source VALUES ('west', ?, ?, 'match')",
                id,
                filled.local.id.value,
            )
            phone.run {
                val backup = settings.backup()
                assertFalse("secret" in gunzip(backup))
                assertIs<Answer.Ok<*>>(settings.readBackup(backup))
            }
        }

    @Test
    fun `an item is described as in a link`() = runBlocking {
        val filled = phone.fill()
        phone.run {
            val everything = objects(Json.parseToJsonElement(gunzip(settings.backup())))
            for (item in listOf(filled.first, filled.second, filled.local)) {
                val link = library.share(item).ok().text()
                val described = Json.parseToJsonElement(link) as JsonObject
                assertTrue(
                    everything.any { it.entries.containsAll(described.entries) },
                    "no $described in the backup",
                )
            }
        }
    }

    @Test
    fun `an empty library makes a backup too`() = runBlocking {
        phone.run {
            val backup = settings.backup()
            assertEquals(0, settings.readBackup(backup).ok().items)
            val before = phone.dump()
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            assertSameContent(before, phone.dump())
            assertIs<Answer.Ok<*>>(settings.readBackup(settings.backup()))
        }
    }

    @Test
    fun `explicit flag round trips through backup and restore`() = runBlocking {
        val yes = online("e1", "Yes").copy(explicit = true)
        val no = online("e2", "No").copy(explicit = false)
        val unknown = online("e3", "Unknown").copy(explicit = null)
        lateinit var backup: ByteArray
        phone.run {
            library.save(listOf(yes, no, unknown), true)
            backup = settings.backup()
        }
        other.run {
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
            val byId = tracks().associateBy { it.id }
            assertEquals(true, byId.getValue(yes.id).explicit)
            assertEquals(false, byId.getValue(no.id).explicit)
            assertEquals(null, byId.getValue(unknown.id).explicit)
        }
    }

    @Test
    fun `a liked track brings its album and artist, and older backups still restore`() =
        runBlocking {
            val artSrc = Source("north", "p1")
            val albSrc = Source("north", "a1")
            val trkSrc = Source("north", "t1")
            val art = person(itemId(artSrc).value, "Ana Ferreira", source = artSrc)
            val alb =
                album(
                    itemId(albSrc).value,
                    "Low Tide",
                    creators = listOf(Creator("Ana Ferreira", art.id, artSrc)),
                    source = albSrc,
                )
            val trk =
                track(
                    itemId(trkSrc).value,
                    "Lumière",
                    creators = listOf(Creator("Ana Ferreira", art.id, artSrc)),
                    parent = Parent("Low Tide", alb.id, albSrc),
                    source = trkSrc,
                )
            lateinit var backup: ByteArray
            phone.run {
                library.like(trk, true)
                backup = settings.backup()
            }
            other.run {
                assertEquals(Answer.Ok(Unit), settings.restore(backup))
                val marks = library.marks.awaitFirst { trk.id in it.liked }
                assertEquals(setOf(trk.id), marks.liked + marks.saved)
                assertEquals(
                    listOf(trk.id),
                    library.details(alb).first().content.items.map { it.id },
                )
                assertEquals(
                    listOf(trk.id),
                    library.details(art).first().content.items.map { it.id },
                )
            }

            // An older backup without parentId or creatorIds must still read and restore cleanly.
            val root = Json.parseToJsonElement(gunzip(backup)).jsonObject
            val strippedItems =
                JsonArray(
                    root.getValue("items").jsonArray.map {
                        JsonObject(it.jsonObject - "parentId" - "creatorIds")
                    },
                )
            val older = gzip("${JsonObject(root + ("items" to strippedItems))}")
            val legacy = Phone()
            try {
                legacy.run {
                    assertIs<Answer.Ok<*>>(settings.readBackup(older))
                    assertEquals(Answer.Ok(Unit), settings.restore(older))
                }
            } finally {
                legacy.close()
            }
        }

    private fun objects(json: JsonElement): List<JsonObject> =
        when (json) {
            is JsonObject -> listOf(json) + json.values.flatMap(::objects)
            is JsonArray -> json.flatMap(::objects)
            else -> emptyList()
        }

    private fun strings(json: JsonElement): List<String> =
        when (json) {
            is JsonObject -> json.keys + json.values.flatMap(::strings)
            is JsonArray -> json.flatMap(::strings)
            else -> listOf(json.toString().trim('"'))
        }.toList()
}
