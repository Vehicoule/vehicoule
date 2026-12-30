package org.vehicoule.engine.sharing

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.library.track
import org.vehicoule.engine.makeList
import org.vehicoule.engine.plugins.loadProvider

/** Rule 1: a link says what the item is, and nothing about who sends it. */
class WhatLeavesTest {
    private val phone = Phone()

    @AfterTest fun clean() = phone.close()

    private fun assertDiscreet(shared: Shared, title: String, vararg ids: String) {
        val text = shared.text()
        assertTrue(title in text, text)
        for (word in listOf("secret", "north", "cover", "http", "file:") + ids) assertFalse(
            text.contains(word, ignoreCase = true),
            "$word in $text",
        )
        assertFalse(Regex("\\d{13}").containsMatchIn(text), "a date in $text")
    }

    @Test
    fun `no plugin, ID or cover leaves with an item`() = runBlocking {
        val item =
            track(
                "secret-id",
                "Lumière",
                creators =
                    listOf(
                        Creator(
                            "Ana Ferreira",
                            ItemId("secret-person"),
                            Source("north", "secret-p"),
                        ),
                    ),
                parent = Parent("Low Tide", ItemId("secret-album"), Source("north", "secret-a")),
                cover = Cover("https://north.example/secret.jpg", "cover:secret-small"),
                source = Source("north", "secret-t1"),
            )
        phone.run {
            assertDiscreet(library.share(item).ok(), "Lumière")
            val list = library.makeList(Universe.MUSIC, "Mine", listOf(item, item))
            val entries = library.entries(list).first().map { it.id.value }
            assertDiscreet(
                library.shareList(list).ok(),
                "Mine",
                list.value,
                *entries.toTypedArray(),
            )
        }
    }

    @Test
    fun `no path leaves with a local file`() = runBlocking {
        phone.folders.put(
            "/secret-folder",
            "secret-artist/secret-01.mp3",
            Tags("Lumière", "Ana Ferreira", "Low Tide", durationMs = 201_000),
            cover = Cover("cover:secret-big", "cover:secret-small"),
        )
        phone.run {
            library.addFolder("/secret-folder", "Secret folder")
            val saved = library.shelf(Shelf.SAVED, Universe.MUSIC).first { it.size == 2 }
            assertEquals(setOf(Kind.TRACK, Kind.ALBUM), saved.map { it.kind }.toSet())
            for (item in saved) {
                val people = item.creators.mapNotNull { it.person?.value }
                assertDiscreet(
                    library.share(item).ok(),
                    item.title,
                    item.id.value,
                    *people.toTypedArray(),
                )
            }
        }
    }

    @Test
    fun `sharing anything but an online playlist needs no network`() = runBlocking {
        phone.run {
            install(loadProvider("north"))
            phone.http.clearRecorded()
            for (example in Examples) {
                for (item in example.items.take(3)) {
                    val online = item.copy(source = Source("north", "t1"))
                    val text = library.share(online).ok().text()
                    assertEquals(
                        JsonPrimitive(item.title),
                        Json.parseToJsonElement(text).jsonObject["t"],
                    )
                }
            }
            val list = library.makeList(Universe.MUSIC, "Mine", example("playlist").items)
            assertTrue("Mine" in library.shareList(list).ok().text())
            assertEquals(emptyList(), phone.http.requests.map { it.url })
        }
    }
}
