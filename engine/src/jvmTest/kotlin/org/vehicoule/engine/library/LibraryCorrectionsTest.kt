package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Creator
import org.vehicoule.api.Kind
import org.vehicoule.api.Parent
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.keep

class LibraryCorrectionsTest {
    private val env = LibraryFixture()
    private val library = env.library

    @AfterTest fun clean() = env.close()

    private suspend fun count() =
        library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM)).first().single().count

    @Test
    fun `a replacement leaves its former album`() = runBlocking {
        env.device.put("/m", "a", Tags("First", album = "Record"))
        library.addFolder("/m", "M")
        assertEquals(1, count())
        env.device.put("/m", "a", Tags("Next"), bytes = 2)
        library.scan()
        assertEquals(0, count())
    }

    @Test
    fun `an album counts unchanged tracks after access returns`() = runBlocking {
        env.device.put("/m", "a", Tags("First", album = "Record", albumArtist = "Artist"))
        library.addFolder("/m", "M")
        env.device.lost += "/m"
        library.scan()
        env.device.put("/n", "b", Tags("Second", album = "Record", albumArtist = "Artist"))
        library.addFolder("/n", "N")
        assertEquals(1, count())
        env.device.lost.clear()
        library.scan()
        assertEquals(2, count())
    }

    @Test
    fun `all three index columns use the same folding and preserve supplementary letters`() =
        runBlocking {
            for ((i, word) in listOf("Άννα", "Ёлка", "ガラス", "한글", "ＡＢＣ", "𠮷").withIndex()) {
                val title = track("t$i", "$word next")
                val author = track("c$i", creators = listOf(Creator("$word next")))
                val parent = track("p$i", parent = Parent("$word next"))
                env.database.use {
                    keep(title)
                    keep(author)
                    keep(parent)
                }
                val ids = listOf(title.id, author.id, parent.id)
                assertEquals(ids, library.search(word, Universe.MUSIC).map { it.id }, word)
                assertEquals(ids, library.search("$word next", Universe.MUSIC).map { it.id }, word)
            }
        }

    @Test
    fun `details follows a source assigned without touching either item`() = runBlocking {
        val remote = track("remote", source = Source("north", "one"))
        val local = track("local")
        env.database.use { keep(local) }
        val started = CompletableDeferred<Unit>()
        val changes = async {
            library.details(remote).onEach { started.complete(Unit) }.take(2).toList()
        }
        started.await()
        env.database.use { sourceQueries.put("north", "one", "local", "match") }
        assertEquals(listOf(remote, local), withTimeout(3000) { changes.await() }.map { it.item })
    }

    @Test
    fun `a waiting folder is listed once despite another scan and add`() = runBlocking {
        library.addFolder("/a", "A")
        library.addFolder("/b", "B")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val listed = mutableListOf<String>()
        env.device.onList = {
            listed += it
            if (it == "/a") {
                entered.complete(Unit)
                release.await()
            }
        }
        val first = async { library.scan() }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { library.scan() }
        val adding = async(start = CoroutineStart.UNDISPATCHED) { library.addFolder("/b", "B") }
        release.complete(Unit)
        first.await()
        second.await()
        adding.await()
        assertEquals(listOf("/a", "/b", "/a"), listed)
    }

    @Test
    fun `finish resets a null position with zero fraction`() = runBlocking {
        val item = book("book")
        env.database.use { keep(item) }
        env.setProgress(item.id, null, 0.0, 100, "page")
        library.finish(listOf(item), true)
        assertEquals(0L, env.query("SELECT position_ms FROM progress") { it.getLong(0) }.single())
    }

    @Test
    fun `a newly imported album counts its tracks on the first scan after access returns`() =
        runBlocking {
            env.device.lost += "/m"
            library.addFolder("/m", "M")
            env.device.lost.clear()
            env.device.put("/m", "a", Tags("First", album = "Record"))
            library.scan()
            assertEquals(1, count())
        }
}
