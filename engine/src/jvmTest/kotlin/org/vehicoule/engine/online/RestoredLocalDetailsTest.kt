package org.vehicoule.engine.online

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Creator
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.itemId
import org.vehicoule.engine.library.LocalLibrary
import org.vehicoule.engine.library.album
import org.vehicoule.engine.library.person
import org.vehicoule.engine.plugins.FakeReply
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.install
import org.vehicoule.engine.sharing.ok

/**
 * After a restore, an album or artist of local files keeps its local content; plugins only fill
 * gaps.
 */
class RestoredLocalDetailsTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest fun clean() = listOf(phone, other).forEach(Phone::close)

    @Test
    fun `an album of local files keeps its files after restore and only adds missing details`() =
        runBlocking {
            val source = Source("north", "a1")
            val online =
                album(
                    itemId(source).value,
                    "Low Tide",
                    listOf(Creator("Ana Ferreira")),
                    source = source,
                )
            lateinit var backup: ByteArray
            other.run {
                library.like(online, true).ok()
                backup = settings.backup()
            }
            phone.http.routeMethod("north", "details") {
                FakeReply.text(
                    """{"item":{"id":"a1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}]},"description":"Notes from North","content":{"items":[{"id":"x1","universe":"music","kind":"track","title":"Lumiere","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]},"rows":[{"title":"Related","items":[{"id":"a2","universe":"music","kind":"album","title":"High Tide","creators":[{"name":"Ana Ferreira"}]}]}]}""",
                )
            }
            phone.run {
                for (i in 1..2) {
                    phone.folders.put(
                        "/m",
                        "a/$i.mp3",
                        Tags(
                            "Shore $i",
                            "Ana Ferreira",
                            "Low Tide",
                            "Ana Ferreira",
                            durationMs = 180_000,
                        ),
                        bytes = 1_000L + i,
                    )
                }
                library.addFolder("/m", "Music").ok()
                settings.restore(backup).ok()
                install(bridgePluginJs("north", methods = listOf("details")))
                val localAlbum =
                    library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first().single()
                val shown = library.details(localAlbum).awaitFirst { !it.loading }
                assertEquals(
                    setOf("Shore 1", "Shore 2"),
                    shown.content.items.map { it.title }.toSet(),
                )
                assertEquals("Notes from North", shown.description)
                assertEquals(listOf("Related"), shown.rows.map { it.title })

                // The two that are here are not all of it: a download asks for the rest.
                val whole = (library as LocalLibrary).whole(localAlbum).awaitFirst { !it.loading }
                assertEquals(listOf("Lumiere"), whole.content.items.map { it.title })

                // With the folder gone, an open page turns to what can be played.
                val open = async {
                    library.details(localAlbum).awaitFirst { d ->
                        d.content.items.any { it.title == "Lumiere" }
                    }
                }
                phone.folders.lost += "/m"
                library.scan()
                open.await()
            }
        }

    @Test
    fun `an artist of local files keeps its local tracks and albums after restore`() = runBlocking {
        val source = Source("north", "p1")
        val online = person(itemId(source).value, "Ana Ferreira").copy(source = source)
        lateinit var backup: ByteArray
        other.run {
            library.like(online, true).ok()
            backup = settings.backup()
        }
        phone.http.routeMethod("north", "details") {
            FakeReply.text(
                """{"item":{"id":"p1","universe":"music","kind":"person","title":"Ana Ferreira"},"description":"Bio from North","content":{"items":[{"id":"x1","universe":"music","kind":"track","title":"Lumiere","creators":[{"name":"Ana Ferreira"}],"durationMs":188000}]},"rows":[{"title":"Albums","items":[{"id":"a2","universe":"music","kind":"album","title":"High Tide","creators":[{"name":"Ana Ferreira"}]}]}]}""",
            )
        }
        phone.run {
            for (i in 1..2) {
                phone.folders.put(
                    "/m",
                    "a/$i.mp3",
                    Tags(
                        "Shore $i",
                        "Ana Ferreira",
                        "Low Tide",
                        "Ana Ferreira",
                        durationMs = 180_000,
                    ),
                    bytes = 1_000L + i,
                )
            }
            library.addFolder("/m", "Music").ok()
            settings.restore(backup).ok()
            install(bridgePluginJs("north", methods = listOf("details")))
            val localArtist =
                library.shelf(Shelf.LIKED, Universe.MUSIC, setOf(Kind.PERSON)).first().single()
            val shown = library.details(localArtist).awaitFirst { !it.loading }
            assertEquals(setOf("Shore 1", "Shore 2"), shown.content.items.map { it.title }.toSet())
            assertEquals(
                listOf("Low Tide"),
                shown.rows.flatMap { it.items }.map { it.title },
            )
            assertEquals("Bio from North", shown.description)
        }
    }
}
