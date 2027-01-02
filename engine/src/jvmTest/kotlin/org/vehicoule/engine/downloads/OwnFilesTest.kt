package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.makeList

/** What the folders of the user hold already. */
class OwnFilesTest {
    private suspend fun DownloadFixture.scanned(vararg titles: String): Map<String, Item> {
        for (title in titles) folders.put(
            "music",
            "$title.ogg",
            Tags(title, "Bay Glass", "Harbour", durationMs = 120_000),
        )
        library.addFolder("music", "Music")
        return library
            .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK, Kind.ALBUM))
            .first { it.size == titles.size + 1 }
            .associateBy { it.title }
    }

    @Test
    fun `a list only downloads what no folder holds, until the file goes`() = downloadsTest {
        val own = scanned("reed").getValue("reed")
        linkedSource(own, Source("quay", "reed"))
        val other = item("rope")
        val list = library.makeList(Universe.MUSIC, "Mixed", listOf(own, other))
        downloads.startList(list)
        assertEquals(2 to 2, done(list).run { done to count })
        assertEquals(setOf(other.id, list), states.keys)
        onlyFile(original("rope"))

        folders.remove("music", "reed.ogg")
        library.scan()
        restart()
        done(own.id)
        assertEquals(2 to 2, done(list).run { done to count })
        contents(listOf(original("reed"), original("rope")))
    }

    @Test
    fun `a list of own files is complete at once, and stays so`() = downloadsTest {
        val own = scanned("reed").getValue("reed")
        val list = library.makeList(Universe.MUSIC, "Own", listOf(own))
        downloads.startList(list)
        done(list)
        assertEquals(setOf(list), states.keys)
        val other = item("rope")
        library.addToList(list, listOf(other))
        done(other.id)
        assertEquals(2 to 2, done(list).run { done to count })
    }

    @Test
    fun `an album or a playlist only downloads what no folder holds`() {
        for (kind in listOf(Kind.ALBUM, Kind.PLAYLIST)) downloadsTest {
            val own = scanned("reed").getValue("reed")
            linkedSource(own, Source("quay", "reed"))
            val group = item("shoal", kind)
            downloads.start(group)
            assertEquals(3 to 3, done(group.id).run { done to count })
            contents(listOf(original("rope"), original("sail")))

            folders.remove("music", "reed.ogg")
            library.scan()
            restart()
            done(own.id)
            assertEquals(3, server.calls.size)
        }
    }

    @Test
    fun `without its plugin, an album or a playlist still shows what a folder holds`() {
        for (kind in listOf(Kind.ALBUM, Kind.PLAYLIST)) downloadsTest {
            linkedSource(scanned("reed").getValue("reed"), Source("quay", "reed"))
            val group = item("shoal", kind)
            downloads.start(group)
            done(group.id)
            engine.plugins.remove("quay")
            val inside = library.details(group).first { !it.loading }.content.items
            assertEquals(listOf("reed", "rope", "sail"), inside.map { it.title }.sorted())
        }
    }

    @Test
    fun `an album that folders hold already is done at once`() = downloadsTest {
        server.members = listOf("reed")
        linkedSource(scanned("reed").getValue("reed"), Source("quay", "reed"))
        val album = item("shoal", Kind.ALBUM)
        downloads.start(album)
        assertEquals(1 to 1, done(album.id).run { done to count })
        restart()
        done(album.id)
        assertEquals(
            listOf(album.id),
            library.shelf(Shelf.DOWNLOADED, Universe.MUSIC).first().map { it.id },
        )
        downloads.remove(setOf(album.id))
        gone(setOf(album.id))
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun `an album is on the device when folders hold all of it`() = downloadsTest {
        val own = scanned("reed", "rope")
        val album = own.getValue("Harbour")
        library.marks.first { it.onDevice == own.values.map { item -> item.id }.toSet() }

        folders.remove("music", "rope.ogg")
        library.scan()
        library.marks.first { it.onDevice == setOf(own.getValue("reed").id) }

        folders.put("music", "rope.ogg", Tags("rope", "Bay Glass", "Harbour"))
        library.scan()
        library.marks.first { album.id in it.onDevice }
        // That plugin may know more songs of it.
        linkedSource(album, Source("quay", "shoal"))
        library.marks.first { album.id !in it.onDevice }
        assertTrue(own.getValue("reed").id in library.marks.value.onDevice)
    }
}
