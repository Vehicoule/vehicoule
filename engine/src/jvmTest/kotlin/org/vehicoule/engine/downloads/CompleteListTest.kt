package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.vehicoule.api.Universe
import org.vehicoule.engine.makeList

class CompleteListTest {
    @Test
    fun `a skipped copy does not keep a song when a later copy leaves`() = downloadsTest {
        val song = item()
        val list = library.makeList(Universe.MUSIC, "Copies", listOf(song))
        downloads.startList(list)
        done(list)
        downloads.remove(setOf(song.id))
        gone(setOf(song.id))
        library.addToList(list, listOf(song))
        done(song.id)
        library.removeFromList(setOf(library.entries(list).first().last().id))
        gone(setOf(song.id))
        storage(0)
        downloads.remove(setOf(list))
        downloads.startList(list)
        done(song.id)
        onlyFile(original(song.title))
    }

    @Test
    fun `an empty downloaded list still follows additions after restart and after emptying`() =
        downloadsTest {
            val list = library.makeList(Universe.MUSIC, "Soundings")
            downloads.startList(list)
            downloads.startList(list)
            downloads.states.first { list in it }
            restart()
            val song = item()
            library.addToList(list, listOf(song, song))
            done(song.id)
            done(list)
            val entries = library.entries(list).first()
            assertEquals(2, entries.size)
            library.removeFromList(setOf(entries.last().id))
            val next = item("beacon")
            library.addToList(list, listOf(next))
            done(next.id)
            done(list)
            contents(listOf(original(song.title), original(next.title)))
            assertEquals(2, server.calls.size)
            library.removeFromList(library.entries(list).first().map { it.id }.toSet())
            gone(setOf(song.id, next.id))
            storage(0)
            assertEquals(setOf(list), states.keys)
            restart()
            library.addToList(list, listOf(song))
            done(song.id)
            done(list)
            onlyFile(original(song.title))
            library.deleteList(list)
            gone(setOf(song.id, list))
            storage(0)
            assertTrue(disk.list().isEmpty())
        }

    @Test
    fun `leaving a list and deleting a list both preserve independently wanted songs`() =
        downloadsTest {
            val a = item()
            val b = item("beam")
            val c = item("net")
            val left = library.makeList(Universe.MUSIC, "Left", listOf(a, b, c))
            val right = library.makeList(Universe.MUSIC, "Right", listOf(a, b))
            downloads.startList(left)
            downloads.startList(right)
            done(left)
            done(right)
            val entries = library.entries(left).first()
            library.removeFromList(setOf(entries.first().id, entries.last().id))
            gone(setOf(c.id))
            contents(listOf(original(a.title), original(b.title)))
            library.deleteList(right)
            gone(setOf(right, a.id))
            onlyFile(original(b.title))
            assertEquals(3, server.calls.size)
            library.deleteList(left)
            gone(setOf(left, b.id))
            storage(0)
        }
}
