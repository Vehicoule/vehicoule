package org.vehicoule.engine.sharing

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.vehicoule.api.Codes
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Received
import org.vehicoule.api.Shared
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine

/** Rules 1, 2 and 7: one format, that the web page and older apps read too. */
class LinkExamplesTest {
    private val phone = Phone()

    @AfterTest fun clean() = phone.close()

    private suspend fun LocalEngine.share(example: Example): Shared =
        if (example.title == null) library.share(example.items.single()).ok()
        else
            library
                .shareList(
                    library.createList(
                        example.items.first().universe,
                        example.title,
                        example.items,
                    ),
                )
                .ok()

    @Test
    fun `every example is read as it was meant`() = runBlocking {
        phone.run {
            for (example in Examples) {
                val received = library.receive(example.link).ok()
                assertEquals(
                    Received(example.title, example.items.map { it.described() }),
                    Received(received.title, received.items.map { it.described() }),
                    example.name,
                )
            }
        }
    }

    @Test
    fun `every example is written with the same names and values, and about as short`() =
        runBlocking {
            for (example in Examples) {
                // Its own library: an item of one example must not be known from another.
                val alone = Phone()
                try {
                    alone.run {
                        val shared = share(example)
                        assertEquals(
                            Json.parseToJsonElement(Shared.Link(example.link).text()),
                            Json.parseToJsonElement(shared.text()),
                            example.name,
                        )
                        val length = (shared as Shared.Link).url.length
                        assertTrue(
                            length <= example.link.length * 11 / 10,
                            "${example.name}: $length characters, not ${example.link.length}",
                        )
                    }
                } finally {
                    alone.close()
                }
            }
        }

    @Test
    fun `nothing empty is written`() = runBlocking {
        phone.run {
            val bare = Item(ItemId("bare"), Universe.MUSIC, Kind.TRACK, "Bare")
            for (item in listOf(bare, bare.copy(codes = Codes(isrc = "")))) {
                assertEquals(
                    Json.parseToJsonElement("""{"u":"m","k":"t","t":"Bare"}"""),
                    Json.parseToJsonElement(library.share(item).ok().text()),
                )
            }
        }
    }

    @Test
    fun `names this version does not know are ignored when read`() = runBlocking {
        phone.run {
            val today = """"u":"m","k":"t","t":"Low Water","c":["Ana Ferreira"],"l":201340"""
            val known = library.receive(linkOf("{$today}")).ok()
            assertEquals("Low Water", known.items.single().title)
            assertEquals(known, library.receive(linkOf("""{"zz":{"a":[1,null]},$today}""")).ok())

            val list = library.receive(linkOf("""{"t":"Mine","zz":true,"e":[{$today}]}""")).ok()
            assertEquals(Received("Mine", known.items), list)

            val codes = """"i":{"isrc":"ZZNOR2600001","zz":"1"}"""
            val item = library.receive(linkOf("{$today,$codes}")).ok().items.single()
            assertEquals(Codes(isrc = "ZZNOR2600001"), item.codes)
        }
    }
}
