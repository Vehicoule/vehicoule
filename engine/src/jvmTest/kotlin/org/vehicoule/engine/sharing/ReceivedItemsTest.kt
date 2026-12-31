package org.vehicoule.engine.sharing

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.ItemId
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.SqliteDriver
import org.vehicoule.engine.library.track
import org.vehicoule.engine.makeList
import org.vehicoule.engine.plugins.loadProvider

/** Rules 5 and 6: what is received is an item like any other, and nothing happens before a tap. */
class ReceivedItemsTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    @Test
    fun `the same description has the same ID, always and everywhere`() = runBlocking {
        suspend fun LocalEngine.ids(examples: List<Example>) = examples.associate { example ->
            example.name to library.receive(example.link).ok().items.map { it.id }
        }
        lateinit var first: Map<String, List<ItemId>>
        phone.run {
            first = ids(Examples)
            // Fixed independently of the current writer and of the compression library.
            assertEquals(
                ItemId("f1e0f5e3-adeb-82de-8f48-d36beaecf3cf"),
                first.getValue("track").single(),
            )
            assertEquals(
                ItemId("b882def4-fc26-8ea3-a341-b8a0e7202d64"),
                first.getValue("track with everything").single(),
            )
            assertEquals(first, ids(Examples))
        }
        phone.run { assertEquals(first, ids(Examples)) }
        other.run { assertEquals(first, ids(Examples.reversed())) }
        // Alone or in a list, it is the same track.
        assertEquals(first.getValue("track").single(), first.getValue("playlist")[0])
    }

    @Test
    fun `a large shared list matches a code even outside the ASCII alphabet`() = runBlocking {
        val rows = List(1000) { """{"u":"m","k":"t","t":"Song $it","i":{"isrc":"É$it"}}""" }
        val file = rows.joinToString(",", """{"v":1,"t":"List","e":[""", "]}").encodeToByteArray()
        phone.run {
            library.like(track("mine", "Different", codes = Codes(isrc = "é500")), true)
            val actual = library.receive(file).ok().items
            assertEquals(1000, actual.size)
            assertEquals(ItemId("mine"), actual[500].id)
        }
    }

    @Test
    fun `the order of the names in the JSON changes nothing`() = runBlocking {
        phone.run {
            val one = library.receive(linkOf("""{"u":"m","k":"t","t":"Low Water","l":5}""")).ok()
            val two = library.receive(linkOf("""{"l":5, "t":"Low Water","k":"t","u":"m"}""")).ok()
            assertEquals("Low Water", one.items.single().title)
            assertEquals(one, two)
        }
    }

    @Test
    fun `two descriptions have two IDs`() = runBlocking {
        val same = """"t":"Low Water","c":["Ana Ferreira"]"""
        val different =
            listOf(
                """{"u":"m","k":"t",$same}""",
                """{"u":"m","k":"a",$same}""",
                """{"u":"v","k":"f",$same}""",
                """{"u":"m","k":"t",$same,"l":201000}""",
                """{"u":"m","k":"t",$same,"l":301000}""",
                """{"u":"m","k":"t","t":"Low Water","c":["Olof Lind"]}""",
                """{"u":"m","k":"t","t":"Low Water","c":["Ana","Ferreira"]}""",
                """{"u":"m","k":"t","t":"Low Water"}""",
                """{"u":"m","k":"t","t":"High Water","c":["Ana Ferreira"]}""",
            )
        phone.run {
            val ids = different.map { library.receive(linkOf(it)).ok().items.single().id }
            assertEquals(different.size, ids.toSet().size, "$ids")
            assertTrue(ids.none { it.value.isBlank() })
        }
    }

    @Test
    fun `what the library surely has comes back as that one`() = runBlocking {
        phone.run {
            val cover = Cover("https://north.example/1.jpg")
            val byTitle =
                track(
                    "mine",
                    "LUMIERE D'ETE",
                    listOf(Creator("ana ferreira")),
                    cover = cover,
                    durationMs = 202_000,
                )
            val byCode =
                track(
                    "coded",
                    "Said another way",
                    codes = Codes(isrc = "zznor2600001"),
                    durationMs = 205_000,
                )
            library.like(byTitle, true)
            library.save(listOf(byCode), true)

            assertEquals(listOf(byTitle), library.receive(example("accents").link).ok().items)
            val coded = library.receive(example("track with everything").link).ok()
            assertEquals(listOf(byCode), coded.items)

            val list = library.receive(example("playlist").link).ok().items
            assertEquals(byTitle, list[2])
            assertEquals("Harbour Lights", list[0].title)
        }
    }

    @Test
    fun `a doubtful one is not taken for the one in the library`() = runBlocking {
        phone.run {
            val longer =
                track(
                    "mine",
                    "Harbour Lights",
                    listOf(Creator("Ana Ferreira")),
                    durationMs = 243_000,
                )
            library.like(longer, true)
            val received = library.receive(example("track").link).ok().items.single()
            assertNotEquals(longer.id, received.id)
            assertEquals(188_000, received.durationMs)
        }
    }

    @Test
    fun `receiving writes nothing and asks nobody`() = runBlocking {
        phone.run {
            library.like(track("mine", "Harbour Lights", listOf(Creator("Ana Ferreira"))), true)
            install(loadProvider("north"))
            // The new plugin is first asked for what the user has: that has to be over.
            withTimeout(5_000) {
                while (phone.rows("SELECT item_id FROM unmatched").isEmpty()) delay(10)
            }
            phone.http.clearRecorded()
            val before = phone.dump()
            for (example in Examples) assertEquals(
                example.items.size,
                library.receive(example.link).ok().items.size,
            )
            assertSameContent(before, phone.dump())
            assertEquals(emptyList(), phone.http.requests.map { it.url })
        }
    }

    @Test
    fun `once liked or put in a list, receiving it again gives nothing twice`() = runBlocking {
        phone.run {
            for (example in Examples) {
                val universe = example.items.first().universe
                repeat(2) {
                    val items = library.receive(example.link).ok().items
                    for (item in items) library.like(item, true)
                    library.save(items, true)
                    val list = library.makeList(universe, "Received", items)
                    assertEquals(
                        items.map { it.id },
                        library.entries(list).first { it.size == items.size }.map { it.item.id },
                        example.name,
                    )
                }
            }
            // One song is there with its code and without: surely the same.
            val distinct =
                Examples.flatMap { it.items }.distinctBy { Triple(it.universe, it.kind, it.title) }
            assertEquals(listOf("${distinct.size}"), phone.rows("SELECT count(*) FROM item"))
            val liked = Universe.entries.sumOf { library.shelf(Shelf.LIKED, it).first().size }
            assertEquals(distinct.size, liked)
        }
    }

    @Test
    fun `a link opens with another provider than the one it came from`() = runBlocking {
        lateinit var link: String
        phone.run {
            install(loadProvider("north"))
            val found = online.search("lumiere", Universe.MUSIC).first { !it.loading }.list.items
            link = (library.share(found.first { it.title == "Lumière" }).ok() as Shared.Link).url
        }
        other.run { sound ->
            install(loadProvider("south"))
            val received = library.receive(link).ok().items.single()
            library.like(received, true)
            player.play(listOf(received))
            assertEquals(
                "https://south.example/77.mp3",
                sound.awaitLoads(1).single().media.location,
            )
            // Finding it did not make another one of it.
            val liked = library.shelf(Shelf.LIKED, Universe.MUSIC).first()
            assertEquals(listOf(received.id), liked.map { it.id })
        }
    }

    @Test
    fun `receiving a link does not hold or wait for the writer`() = runBlocking {
        phone.run {
            val existing =
                track(
                    "mine",
                    "Harbour Lights",
                    listOf(Creator("Ana Ferreira")),
                    durationMs = 188_000,
                )
            library.like(existing, true)
            SqliteDriver(phone.library.path) {}
                .use { probe ->
                    probe.execute(null, "PRAGMA busy_timeout = 5000", 0)
                    probe.execute(null, "BEGIN IMMEDIATE", 0)
                    try {
                        val received = library.receive(example("track").link).ok().items.single()
                        assertEquals(existing.id, received.id)
                    } finally {
                        probe.execute(null, "ROLLBACK", 0)
                    }
                }
        }
    }
}
