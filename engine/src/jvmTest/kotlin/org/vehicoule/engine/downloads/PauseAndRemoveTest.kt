package org.vehicoule.engine.downloads

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.makeList

class PauseAndRemoveTest {
    @Test
    fun `pause preserves the prefix and resume reuses it after a restart`() = downloadsTest {
        val song = item()
        val gate = Gate()
        server.respond = { call ->
            Response(
                original(call.key),
                beforeRead = {
                    if (it == CHUNK && call.number == 1) gate.stop()
                },
            )
        }
        downloads.start(song)
        gate.reached.await()
        downloads.pause(setOf(song.id))
        status(song.id, DownloadStatus.PAUSED)
        restart(gate)
        status(song.id, DownloadStatus.PAUSED)
        val part = disk.list().keys.single()
        assertTrue(part.endsWith(".part"))
        assertContentEquals(original(song.title).copyOf(CHUNK), disk.read(part))
        downloads.resume(setOf(song.id))
        done(song.id)
        assertEquals(listOf("bytes=0-", "bytes=$CHUNK-"), server.calls.map { it.range })
        onlyFile(original(song.title))
    }

    @Test fun `pause just before rename keeps the partial file`() = race(Step.RENAMING, true)

    @Test fun `pause while rename returns cannot publish done`() = race(Step.RENAMED, true)

    @Test
    fun `removing a paused song after rename deletes its file`() =
        race(Step.RENAMED, pause = true, resume = false)

    @Test fun `remove just before rename cannot leave an orphan`() = race(Step.RENAMING, false)

    @Test
    fun `remove while rename returns cannot publish done or leave an orphan`() =
        race(Step.RENAMED, false)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun race(step: Step, pause: Boolean, resume: Boolean = true) = downloadsTest {
        val song = item()
        val gate = files.stopAt(step)
        val seen = CopyOnWriteArrayList<DownloadStatus>()
        val observer =
            test.launch(UnconfinedTestDispatcher(clock)) {
                downloads.states.collect { map -> map[song.id]?.let { seen += it.status } }
            }
        try {
            downloads.start(song)
            gate.reached.await()
            val command =
                test.async(dispatcher, start = CoroutineStart.UNDISPATCHED) {
                    if (pause) downloads.pause(setOf(song.id)) else downloads.remove(setOf(song.id))
                }
            drainCommands()
            gate.release()
            command.await()
            if (pause) status(song.id, DownloadStatus.PAUSED) else gone(setOf(song.id))
            assertTrue(library.shelf(Shelf.DOWNLOADED, song.universe).first().isEmpty())
            if (pause) {
                val name = disk.list().keys.single()
                if (step == Step.RENAMING) assertTrue(name.endsWith(".part"))
                assertContentEquals(original(song.title), disk.read(name))
                if (!resume) {
                    downloads.remove(setOf(song.id))
                    gone(setOf(song.id))
                }
            }
            if (!pause || !resume) {
                storage(0)
                assertTrue(disk.list().isEmpty())
            }
            observer.cancelAndJoin()
            assertFalse(DownloadStatus.DONE in seen, seen.toString())
            if (pause && resume) {
                downloads.resume(setOf(song.id))
                done(song.id)
                onlyFile(original(song.title))
            }
        } finally {
            gate.release()
            observer.cancel()
        }
    }

    @Test fun `a list pauses and resumes as a whole`() = pauseGroup(album = false)

    @Test fun `an album pauses and resumes as a whole`() = pauseGroup(album = true)

    private fun pauseGroup(album: Boolean) = downloadsTest {
        val group = item("east", Kind.ALBUM)
        val id =
            if (album) group.id
            else library.makeList(Universe.MUSIC, "East", server.members.map { item(it) })
        val gate = Gate()
        server.respond = { Response(original(it.key), beforeRead = { gate.stop() }) }
        if (album) downloads.start(group) else downloads.startList(id)
        gate.reached.await()
        downloads.pause(setOf(id))
        downloads.states.first { map ->
            map.size == 4 && map.values.all { it.status == DownloadStatus.PAUSED }
        }
        gate.release()
        downloads.resume(setOf(id))
        done(id)
        contents(server.members.map { original(it) })
    }

    @Test fun `resume retries the failed members of a list`() = retryGroup(album = false)

    @Test fun `resume retries the failed members of an album`() = retryGroup(album = true)

    private fun retryGroup(album: Boolean) = downloadsTest {
        val group = item("west", Kind.ALBUM)
        val id =
            if (album) group.id
            else library.makeList(Universe.MUSIC, "West", server.members.map { item(it) })
        server.resolve = { 410 }
        if (album) downloads.start(group) else downloads.startList(id)
        downloads.states.first { map ->
            map.size == 4 && map.values.all { it.status == DownloadStatus.FAILED }
        }
        server.resolve = { 200 }
        downloads.resume(setOf(id))
        done(id)
        contents(server.members.map { original(it) })
    }
}
