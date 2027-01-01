package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Connection
import org.vehicoule.engine.HttpFailed
import org.vehicoule.engine.makeList
import org.vehicoule.engine.plugins.FakeReply

class DownloadGroupsTest {
    @Test
    fun `starting twice adds a single file and shelf entry`() = downloadsTest {
        val song = item()
        downloads.start(song)
        downloads.start(song)
        done(song.id)
        downloads.start(song)
        restart()
        done(song.id)
        assertEquals(
            listOf(song.id),
            library.shelf(Shelf.DOWNLOADED, song.universe).first().map { it.id },
        )
        assertEquals(listOf(song.title), server.calls.map { it.key })
        onlyFile(original(song.title))
        downloads.remove(setOf(song.id))
        gone(setOf(song.id))
        storage(0)
        assertTrue(library.shelf(Shelf.DOWNLOADED, song.universe).first().isEmpty())
    }

    @Test
    fun `albums playlists and series take every page once and keep that snapshot`() {
        for (kind in listOf(Kind.ALBUM, Kind.PLAYLIST, Kind.SERIES)) downloadsTest {
            val group = item("shores", kind)
            if (kind == Kind.SERIES) server.assets = { listOf(Asset(it, "media", "video/mp4")) }
            val keys = server.members
            downloads.start(group)
            done(group.id)
            assertEquals(keys.sorted(), server.calls.map { it.key }.sorted())
            assertTrue(library.shelf(Shelf.DOWNLOADING, group.universe).first().isEmpty())
            val shelf = library.shelf(Shelf.DOWNLOADED, group.universe).first()
            assertEquals(listOf(group.id), shelf.filter { it.kind == kind }.map { it.id })
            val items = shelf.filter { it.kind != kind }
            assertEquals(keys.sorted(), items.map { it.title }.sorted())
            assertEquals(items.map { it.id }.toSet() + group.id, states.keys)
            val pages = server.http.requests.filter { it.url.startsWith("$SITE/page/") }
            assertEquals(listOf("0", "1", "2"), pages.map { it.url.substringAfterLast('/') })
            server.members = listOf("other")
            downloads.start(group)
            restart()
            done(group.id)
            assertEquals(keys.sorted(), server.calls.map { it.key }.sorted())
            contents(keys.map { original(it) })
            downloads.remove(setOf(group.id))
            downloads.states.first { it.isEmpty() }
            storage(0)
        }
    }

    @Test
    fun `an album a list and a direct request release only their own reasons`() = downloadsTest {
        val album = item("shoal", Kind.ALBUM)
        downloads.start(album)
        done(album.id)
        val tracks = library.shelf(Shelf.DOWNLOADED, Universe.MUSIC, setOf(Kind.TRACK))
        val songs = tracks.first().sortedBy { it.title }
        assertEquals(3, songs.size)
        val list = library.makeList(Universe.MUSIC, "Pier", songs.take(2))
        downloads.startList(list)
        done(list)
        downloads.start(songs.first())
        downloads.remove(setOf(album.id))
        gone(setOf(album.id, songs.last().id))
        done(list)
        contents(songs.take(2).map { original(it.title) })
        downloads.remove(setOf(list))
        gone(setOf(list, songs[1].id))
        done(songs.first().id)
        onlyFile(original(songs.first().title))
        assertEquals(3, server.calls.size)
        downloads.remove(setOf(songs.first().id))
        downloads.states.first { it.isEmpty() }
        storage(0)
    }

    @Test
    fun `removing a list keeps only the song also requested directly`() = downloadsTest {
        val wanted = item()
        val other = item("float")
        val list = library.makeList(Universe.MUSIC, "Pier", listOf(wanted, other))
        downloads.startList(list)
        done(list)
        downloads.start(wanted)
        downloads.remove(setOf(list))
        gone(setOf(list, other.id))
        assertEquals(setOf(wanted.id), states.keys)
        done(wanted.id)
        onlyFile(original(wanted.title))
        assertEquals(2, server.calls.size)
        downloads.remove(setOf(wanted.id))
        gone(setOf(wanted.id))
        storage(0)
    }

    @Test
    fun `removing an item clears all its reasons without deleting list entries`() = downloadsTest {
        val song = item()
        val other = item("kept")
        val list = library.makeList(Universe.MUSIC, "West", listOf(song, other))
        downloads.start(song)
        downloads.startList(list)
        done(list)
        downloads.remove(setOf(song.id))
        gone(setOf(song.id))
        restart()
        done(list)
        assertEquals(setOf(list, other.id), states.keys)
        assertEquals(listOf(song.id, other.id), library.entries(list).first().map { it.item.id })
        onlyFile(original(other.title))
    }

    @Test
    fun `removing an album while its pages are loading does not resurrect it`() = downloadsTest {
        val album = item("tide", Kind.ALBUM)
        val gate = Gate()
        server.http.route("$SITE/page/tide/0") {
            gate.stop()
            FakeReply.text("""["reed"]""")
        }
        val loading = test.launch { downloads.start(album) }
        gate.reached.await()
        downloads.remove(setOf(album.id))
        gate.release()
        loading.join()
        assertTrue(states.isEmpty())
    }

    @Test
    fun `an album without its songs yet is there to be shown`() = downloadsTest {
        suspend fun asked(expected: List<ItemId>) {
            downloads.asked.first { items -> items.map { it.id } == expected }
        }
        val album = item("tide", Kind.ALBUM)
        val gate = Gate()
        var attempts = 0
        server.http.route("$SITE/page/tide/0") {
            if (++attempts == 1) throw HttpFailed(HttpFailed.Reason.OFFLINE)
            gate.stop()
            FakeReply.text("""["reed"]""")
        }
        downloads.start(album)
        status(album.id, DownloadStatus.FAILED)
        asked(listOf(album.id))
        downloads.resume(setOf(album.id))
        gate.reached.await()
        status(album.id, DownloadStatus.WAITING)
        asked(listOf(album.id))
        gate.release()
        done(album.id)
        asked(emptyList())
    }

    @Test
    fun `what was downloaded opens without a network, whatever the plugin said of it`() {
        for (kind in listOf(Kind.ALBUM, Kind.PLAYLIST, Kind.SERIES)) downloadsTest {
            val group = item("shores", kind)
            if (kind == Kind.SERIES) server.assets = { listOf(Asset(it, "media", "video/mp4")) }
            server.members = listOf("wave", "reed", "float")
            // Here before the others, and still the last one of the group.
            val single = item("float", if (kind == Kind.SERIES) Kind.EPISODE else Kind.TRACK)
            downloads.start(single)
            done(single.id)
            downloads.start(group)
            done(group.id)
            for (page in listOf("shores", "float")) server.http.route("$SITE/page/$page/0") {
                throw HttpFailed(HttpFailed.Reason.OFFLINE)
            }
            restart()
            val details = library.details(group).first { !it.loading }
            assertEquals(server.members, details.content.items.map { it.title })
            assertTrue(library.details(single).first { !it.loading }.content.items.isEmpty())
            // The page that is open sees it go.
            var isRemoved = false
            library.details(group).first {
                if (!it.loading && !isRemoved) {
                    isRemoved = true
                    downloads.remove(setOf(group.id))
                }
                !it.loading && it.content.items.isEmpty()
            }
        }
    }

    @Test
    fun `an album paused while its pages are loading waits for the user`() = downloadsTest {
        val album = item("tide", Kind.ALBUM)
        val gate = Gate()
        var attempts = 0
        server.http.route("$SITE/page/tide/0") {
            attempts++
            gate.stop()
            FakeReply.text("""["reed"]""")
        }
        downloads.start(album)
        gate.reached.await()
        downloads.pause(setOf(album.id))
        status(album.id, DownloadStatus.PAUSED)
        assertEquals(listOf(album.id), downloads.asked.value.map { it.id })
        gate.release()
        network.connection.value = Connection.NONE
        network.connection.value = Connection.FREE
        drainCommands()
        assertEquals(DownloadStatus.PAUSED, states[album.id]?.status)
        assertEquals(1, attempts)
        assertTrue(server.calls.isEmpty())
        downloads.resume(setOf(album.id))
        done(album.id)
        assertEquals(2, attempts)
        assertTrue(downloads.asked.value.isEmpty())
    }

    @Test
    fun `removing an album while resume reloads its pages does not resurrect it`() = downloadsTest {
        val album = item("shoal-retry", Kind.ALBUM)
        val gate = Gate()
        var attempts = 0
        server.http.route("$SITE/page/shoal-retry/0") {
            if (++attempts == 1) throw HttpFailed(HttpFailed.Reason.OFFLINE)
            gate.stop()
            FakeReply.text("""["reed"]""")
        }
        downloads.start(album)
        status(album.id, DownloadStatus.FAILED)
        downloads.resume(setOf(album.id))
        gate.reached.await()
        downloads.remove(setOf(album.id))
        gate.release()
        drainCommands()
        assertTrue(states.isEmpty())
    }
}
